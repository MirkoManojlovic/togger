package com.togger.dump

import cats.effect.IO
import cats.implicits._
import com.togger.dump.DayOfWeekCodec._
import com.togger.logging.TgLogging
import com.togger.project.ProjectError.DumpManifestMissing
import com.togger.project.ProjectError.NotAssignedToProject
import com.togger.project.ProjectError.ProjectError
import com.togger.task.TaskLabel
import com.togger.task.TaskStatus
import com.togger.util.SplunkMacro.sp
import doobie.Transactor
import doobie.implicits._
import io.circe.Decoder
import io.circe.generic.auto._

import java.util.UUID

class DataImportService(
  dataExportRepo: DataExportRepo,
  dataImportRepo: DataImportRepo,
  dataExportTreeStore: DataExportTreeStore,
  transactor: Transactor[IO]
) extends TgLogging {

  private type Maybe[A] = Either[DataImportEntityResult, A]

  def importProject(
    projectId: UUID,
    accountId: UUID,
    projectFolderPath: String
  ): IO[Either[ProjectError, DataImportResult]] = {
    logger.info(s"Importing project ${sp(projectId)} from ${sp(projectFolderPath)} requested by ${sp(accountId)}")
    timed("import total", projectId)(importProjectSteps(projectId, accountId, projectFolderPath))
  }

  private def importProjectSteps(
    projectId: UUID,
    accountId: UUID,
    projectFolderPath: String
  ): IO[Either[ProjectError, DataImportResult]] =
    timed("check assignment", projectId)(dataExportRepo.isAssigned(projectId, accountId).transact(transactor)).flatMap {
      assigned =>
        if (!assigned) IO.pure(Left(NotAssignedToProject))
        else
          readTree(projectId, projectFolderPath) match {
            case None => IO.pure(Left(DumpManifestMissing))
            case Some((importPath, index, projectDump)) =>
              importFromTree(projectId, accountId, importPath, index, projectDump)
          }
    }

  /** Creates the project in the organization from the exported `project.json`, then imports the rest of the tree into
    * it.
    */
  def importNewProject(
    organizationId: UUID,
    accountId: UUID,
    projectFolderPath: String
  ): IO[Either[ProjectError, (UUID, DataImportResult)]] = {
    logger.info(
      s"Importing a new project into ${sp(organizationId)} from ${sp(projectFolderPath)} requested by ${sp(accountId)}"
    )
    readTree(organizationId, projectFolderPath) match {
      case None => IO.pure(Left(DumpManifestMissing))
      case Some((importPath, index, projectDump)) =>
        timed("create project", organizationId)(
          dataImportRepo.createProject(organizationId, accountId, projectDump.project).transact(transactor)
        ).flatMap {
          case Left(error) => IO.pure(Left(error))
          case Right(project) =>
            timed("import total", project.id)(importFromTree(project.id, accountId, importPath, index, projectDump))
              .map(_.map(project.id -> _))
        }
    }
  }

  private def readTree(logId: UUID, projectFolderPath: String): Option[(String, ExportIndex, ProjectDumpData)] =
    timedNow("read index and project file", logId)(for {
      importPath <- dataExportTreeStore.resolveImportFolder(projectFolderPath)
      index <- dataExportTreeStore.readIndexAtPath(importPath).toOption
      projectDump <- dataExportTreeStore
        .readEntityJson(importPath, index, DataExportEntityType.Project, firstId(index, DataExportEntityType.Project))
        .flatMap(_.as[ProjectDumpData].left.map(_.getMessage))
        .toOption
    } yield (importPath, index, projectDump))

  /** Logs how long a step of the import took, so a slow import can be traced to the step responsible. */
  private def timed[A](step: String, projectId: UUID)(io: IO[A]): IO[A] =
    io.timed.flatMap { case (duration, result) => IO(logStep(step, projectId, duration.toMillis)).as(result) }

  private def timedNow[A](step: String, projectId: UUID)(block: => A): A = {
    val start = System.nanoTime()
    val result = block
    logStep(step, projectId, (System.nanoTime() - start) / 1000000)
    result
  }

  private def logStep(step: String, projectId: UUID, millis: Long): Unit =
    logger.info(s"Import step ${sp(step)} of ${sp(projectId)} took ${sp(millis)} ms")

  private def firstId(index: ExportIndex, entityType: DataExportEntityType): UUID =
    index.entriesOf(entityType).keys.headOption.getOrElse(new UUID(0L, 0L))

  private def importFromTree(
    projectId: UUID,
    accountId: UUID,
    importPath: String,
    index: ExportIndex,
    projectDump: ProjectDumpData
  ): IO[Either[ProjectError, DataImportResult]] = {
    val read = new TreeReader(importPath, index)
    val (statusesMalformed, statuses, labelsMalformed, labels, projectLabelsMalformed, projectLabels) =
      timedNow("read statuses and labels", projectId) {
        val (statusesMalformed, statuses) = read.all[TaskStatus](DataExportEntityType.TaskStatus)
        val (labelsMalformed, labels) = read.all[TaskLabel](DataExportEntityType.TaskLabel)
        val (projectLabelsMalformed, projectLabels) = read.all[ProjectLabelDumpData](DataExportEntityType.ProjectLabel)
        (statusesMalformed, statuses, labelsMalformed, labels, projectLabelsMalformed, projectLabels)
      }

    timed("resolve account mappings", projectId)(
      dataImportRepo
        .resolveAccountMappings(index.exportedBy :: projectDump.referencedAccounts)
        .transact(transactor)
    ).flatMap {
      case Left(error) => IO.pure(Left(error))
      case Right(accountIdMap) =>
        timed("reconcile statuses and labels", projectId)(
          dataImportRepo
            .prepareImport(projectId, projectDump, statuses, labels, projectLabels)
            .transact(transactor)
        ).flatMap { prepared =>
          val remap = new Remapper(projectId, accountId, accountIdMap, prepared.ids)
          for {
            state <- timed("load existing project state", projectId)(
              dataImportRepo.loadImportState(projectId).transact(transactor)
            )
            project <- dataImportRepo
              .mergeProject(projectId, projectDump.project)
              .transact(transactor)
              .attempt
              .map(_.fold(e => failed(DataExportEntityType.Project, projectId, e), identity))
            deletions <- dataImportRepo
              .applyTombstones(projectId, index.deleted, state)
              .transact(transactor)
              .attempt
              .map(_.fold(e => List(failed(DataExportEntityType.Project, projectId, e)), identity))
            milestones <- mergeAll[MilestoneDumpData](
              projectId,
              read,
              DataExportEntityType.Milestone,
              tombstoned(read, state)
            )(m =>
              clearingTombstone(projectId, state, DataExportEntityType.Milestone, m.milestone.id)(
                dataImportRepo.mergeMilestone(remap.milestone(m), state)
              )
            )
            tasks <- mergeAll[TaskDumpData](projectId, read, DataExportEntityType.Task, tombstoned(read, state))(t =>
              clearingTombstone(projectId, state, DataExportEntityType.Task, t.task.id)(
                dataImportRepo.mergeTask(remap.task(t), state)
              )
            )
            logEntries <- mergeAll[LogEntryDumpData](
              projectId,
              read,
              DataExportEntityType.LogEntry,
              tombstoned(read, state)
            )(le =>
              clearingTombstone(projectId, state, DataExportEntityType.LogEntry, le.logEntry.id)(
                dataImportRepo.mergeLogEntry(remap.logEntry(le), state)
              )
            )
            templates <- mergeAll[TaskTemplateDumpData](projectId, read, DataExportEntityType.TaskTemplate)(t =>
              dataImportRepo.mergeTaskTemplate(remap.taskTemplate(t))
            )
            stepTemplates <- mergeStepTemplates(projectId, read, remap)
            stepTemplateTargets <- IO.pure(stepTemplates._1)
            milestoneTemplates <- mergeAll[MilestoneTemplateDumpData](
              projectId,
              read,
              DataExportEntityType.MilestoneTemplate
            )(t => dataImportRepo.mergeMilestoneTemplate(remap.milestoneTemplate(t, stepTemplateTargets)))
            timeboxes <- mergeAll[TimeboxDumpData](projectId, read, DataExportEntityType.Timebox)(t =>
              dataImportRepo.mergeTimebox(remap.timebox(t))
            )
            prompts <- mergeAll[TgPromptTemplateDumpData](projectId, read, DataExportEntityType.TgPromptTemplate)(p =>
              dataImportRepo.mergeTgPromptTemplate(remap.tgPromptTemplate(p))
            )
            members <- readMembers(read).fold(
              malformed => IO.pure(List(malformed)),
              members =>
                dataImportRepo
                  .mergeMembers(projectId, members.accountIds.map(remap.account))
                  .transact(transactor)
                  .attempt
                  .map(_.fold(e => failed(DataExportEntityType.Members, projectId, e), identity))
                  .map(List(_))
            )
          } yield Right(
            DataImportResult(
              importPath,
              statusesMalformed ++ labelsMalformed ++ projectLabelsMalformed ++ prepared.results ++
                (project :: milestones) ++ deletions ++ tasks ++ logEntries ++ templates ++ stepTemplates._2 ++ milestoneTemplates ++ timeboxes ++ prompts ++ members
            )
          )
        }
    }
  }

  /** Merges the milestone step templates. The milestone templates refer to them, so the ids they were merged into are
    * returned together with the results.
    */
  private def mergeStepTemplates(
    projectId: UUID,
    read: TreeReader,
    remap: Remapper
  ): IO[(Map[UUID, UUID], List[DataImportEntityResult])] = {
    val (malformed, dumps) = read.all[MilestoneStepTemplateDumpData](DataExportEntityType.MilestoneStepTemplate)
    val remapped = dumps.map(remap.milestoneStepTemplate)
    dataImportRepo.stepTemplateTargets(projectId, remapped).transact(transactor).flatMap { targets =>
      remapped
        .sortBy(_.template.id)
        .traverse { dump =>
          dataImportRepo
            .mergeMilestoneStepTemplate(dump, targets.get(dump.template.id))
            .transact(transactor)
            .attempt
            .map(_.fold(e => failed(DataExportEntityType.MilestoneStepTemplate, dump.template.id, e), identity))
        }
        .map(results => targets -> (malformed ++ results))
    }
  }

  private def readMembers(read: TreeReader): Maybe[MembersDumpData] =
    read.one[MembersDumpData](DataExportEntityType.Members, firstId(read.index, DataExportEntityType.Members))

  /** Merges the entities of one type one by one, and logs how long reading their files took against merging them. */
  private def mergeAll[A: Decoder](
    projectId: UUID,
    read: TreeReader,
    entityType: DataExportEntityType,
    skip: (DataExportEntityType, UUID) => Option[DataImportEntityResult] = (_, _) => None
  )(
    merge: A => doobie.ConnectionIO[DataImportEntityResult]
  ): IO[List[DataImportEntityResult]] =
    read.index
      .entriesOf(entityType)
      .keys
      .toList
      .sorted
      .traverse { id =>
        for {
          readStart <- IO(System.nanoTime())
          readResult = skip(entityType, id).fold(read.one[A](entityType, id))(Left(_))
          mergeStart <- IO(System.nanoTime())
          result <- readResult match {
            case Left(malformedOrSkipped) => IO.pure(malformedOrSkipped)
            case Right(data) =>
              merge(data).transact(transactor).attempt.map(_.fold(e => failed(entityType, id, e), identity))
          }
          mergeEnd <- IO(System.nanoTime())
        } yield (result, mergeStart - readStart, mergeEnd - mergeStart)
      }
      .flatMap { timedResults =>
        val readMillis = timedResults.map(_._2).sum / 1000000
        val mergeMillis = timedResults.map(_._3).sum / 1000000
        IO(
          logger.info(
            s"Import step ${sp(s"merge ${entityType.folder}")} of ${sp(projectId)}: ${sp(timedResults.size)} entities, " +
              s"reading files took ${sp(readMillis)} ms, merging took ${sp(mergeMillis)} ms"
          )
        ).as(timedResults.map(_._1))
      }

  /** An entity the project deleted stays deleted unless the tree changed it after the deletion. */
  private def tombstoned(read: TreeReader, state: DataImportRepo#ProjectImportState)(
    entityType: DataExportEntityType,
    id: UUID
  ): Option[DataImportEntityResult] =
    for {
      deletedAt <- state.tombstones.get((entityType.folder, id))
      if !dataExportTreeStore.changedAt(read.path, read.index, entityType, id).exists(_.isAfter(deletedAt))
    } yield DataImportEntityResult.skipped(entityType, id, "deleted in the project and not changed since")

  /** An entity that comes back after it was deleted in the project is no longer deleted. */
  private def clearingTombstone(
    projectId: UUID,
    state: DataImportRepo#ProjectImportState,
    entityType: DataExportEntityType,
    id: UUID
  )(merged: doobie.ConnectionIO[DataImportEntityResult]): doobie.ConnectionIO[DataImportEntityResult] =
    if (state.tombstones.contains((entityType.folder, id)))
      merged.flatTap(_ => dataImportRepo.clearTombstone(projectId, entityType.folder, id))
    else merged

  private def failed(entityType: DataExportEntityType, id: UUID, e: Throwable) =
    DataImportEntityResult.failed(entityType, id, DataImportStatus.Failed, String.valueOf(e.getMessage))

  /** Reads the files of the tree, verified against the hashes in the index. */
  private class TreeReader(val path: String, val index: ExportIndex) {

    def one[A: Decoder](entityType: DataExportEntityType, id: UUID): Maybe[A] =
      dataExportTreeStore
        .readEntityJson(path, index, entityType, id)
        .flatMap(_.as[A].left.map(_.getMessage))
        .left
        .map(error => DataImportEntityResult.failed(entityType, id, DataImportStatus.Malformed, error))

    /** The readable entities, and a result for each one that could not be read. */
    def all[A: Decoder](entityType: DataExportEntityType): (List[DataImportEntityResult], List[A]) = {
      val read = index.entriesOf(entityType).keys.toList.sorted.map(id => one[A](entityType, id))
      (read.collect { case Left(malformed) => malformed }, read.collect { case Right(data) => data })
    }

  }

  /** Points exported entities at the target project, the mapped accounts and the reconciled statuses and labels. */
  private class Remapper(
    projectIdDb: UUID,
    importingAccountId: UUID,
    accountIdMap: Map[UUID, UUID],
    ids: DataImportRepo#ReconciledIds
  ) {

    def account(id: UUID): UUID = accountIdMap.getOrElse(id, id)
    private def accountOpt(id: Option[UUID]): Option[UUID] = id.map(account)
    private def label(id: UUID): UUID = ids.taskLabelIds.getOrElse(id, id)

    def task(data: TaskDumpData): TaskDumpData =
      data.copy(
        task = data.task.copy(projectId = projectIdDb, createdBy = account(data.task.createdBy)),
        taskVersions = data.taskVersions.map(v =>
          v.copy(
            taskStatusId = ids.taskStatusIds.getOrElse(v.taskStatusId, v.taskStatusId),
            assignedTo = accountOpt(v.assignedTo),
            closedBy = accountOpt(v.closedBy)
          )
        ),
        labelIds = data.labelIds.map(label)
      )

    def logEntry(data: LogEntryDumpData): LogEntryDumpData =
      data.copy(
        logEntry = data.logEntry.copy(createdBy = account(data.logEntry.createdBy)),
        versions = data.versions.map(v => v.copy(createdBy = account(v.createdBy)))
      )

    def milestoneStepTemplate(data: MilestoneStepTemplateDumpData): MilestoneStepTemplateDumpData =
      data.copy(template = data.template.copy(projectId = projectIdDb, createdBy = account(data.template.createdBy)))

    /** The steps point at the step templates that the project has, whichever id the dump knows them by. */
    def milestoneTemplate(
      data: MilestoneTemplateDumpData,
      stepTemplateTargets: Map[UUID, UUID]
    ): MilestoneTemplateDumpData =
      data.copy(
        template = data.template.copy(projectId = projectIdDb, createdBy = account(data.template.createdBy)),
        versions =
          data.versions.map(v => v.copy(stages = v.stages.map(_.map(id => stepTemplateTargets.getOrElse(id, id)))))
      )

    def milestone(data: MilestoneDumpData): MilestoneDumpData =
      data.copy(milestone = data.milestone.copy(projectId = projectIdDb))

    def taskTemplate(data: TaskTemplateDumpData): TaskTemplateDumpData =
      data.copy(template =
        data.template.copy(
          projectId = projectIdDb,
          taskLabelId = data.template.taskLabelId.map(label),
          createdBy = account(data.template.createdBy)
        )
      )

    /** Prompts belong to an account, not to the project: they are imported for the account that imports. */
    def tgPromptTemplate(data: TgPromptTemplateDumpData): TgPromptTemplateDumpData =
      data.copy(tgPromptTemplate = data.tgPromptTemplate.copy(createdBy = importingAccountId))

    def timebox(data: TimeboxDumpData): TimeboxDumpData =
      data.copy(timebox = data.timebox.copy(projectId = projectIdDb))

  }

}
