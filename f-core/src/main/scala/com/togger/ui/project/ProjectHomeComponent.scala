package com.togger.ui.project

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import cats.syntax.all._
import com.raquo.laminar.api.L._
import com.togger.common.TgClock
import com.togger.common.TgResponseTypes.TgRespIO
import com.togger.common.WorkDayCalendar
import com.togger.dto.FindMilestoneResp
import com.togger.dto.FindMilestoneStepResp
import com.togger.dto.FindMilestoneSummaryResp
import com.togger.dto.FindProjectResp
import com.togger.dto.FindTaskRespFull
import com.togger.dto.FindTaskStatusResp
import com.togger.dto.FindTimeboxResp
import com.togger.dto.MilestoneFilter
import com.togger.dto.SearchAccountDto
import com.togger.dto.TaskFilter
import com.togger.markdown.TgMarkdown
import com.togger.milestone.MilestoneStatus
import com.togger.routes.FrontendPage
import com.togger.routes.Pages._
import com.togger.routes.TgRouter
import com.togger.ui.auth.TgCard
import com.togger.ui.components.TgBadge
import com.togger.ui.components.TgBadgeColor
import com.togger.ui.components.TgProgressColor
import com.togger.ui.components.TgProgressComponent
import com.togger.ui.components.TgTab
import com.togger.ui.components.TgTabs
import com.togger.ui.components.pagination.PaginatedLoader
import com.togger.ui.milestone.MilestoneEstimation
import com.togger.ui.milestone.MilestoneFeService
import com.togger.ui.milestone.MilestoneStepFeService
import com.togger.ui.milestone.MilestoneStepsGraphComponent
import com.togger.ui.milestone.MilestoneSummaryFeService
import com.togger.ui.milestone.MilestoneTabs
import com.togger.ui.milestone.MilestoneTaskRows
import com.togger.ui.modal.ModalFactory
import com.togger.ui.organization.TgIcons
import com.togger.ui.spinner.SpinnerService
import com.togger.ui.task.DateEmoji
import com.togger.ui.task.TaskFeService
import com.togger.ui.task.TaskPreviewComponent
import com.togger.ui.task.TaskStatusFeService
import com.togger.ui.task.TaskStatusesState
import com.togger.ui.task.TgDateFormater
import com.togger.ui.teamdaily.TeamDailyTaskBadges
import com.togger.ui.timebox.TimeboxFeService
import com.togger.ui.timebox.TimeboxReviewStats
import com.togger.ui.timebox.TimeboxUi
import com.togger.ui.timebox.gantt.TimeboxReviewGanttComponent

import java.time.DayOfWeek
import java.util.UUID

class ProjectHomeComponent(
  projectService: ProjectService,
  milestoneService: MilestoneFeService,
  milestoneSummaryService: MilestoneSummaryFeService,
  milestoneStepService: MilestoneStepFeService,
  timeboxService: TimeboxFeService,
  taskService: TaskFeService,
  taskStatusService: TaskStatusFeService,
  router: TgRouter[FrontendPage],
  spinnerService: SpinnerService,
  tgDateFormater: TgDateFormater,
  tgMarkdown: TgMarkdown,
  tgClock: TgClock,
  modalFactory: ModalFactory,
  milestoneExpandStore: MilestoneExpandStore,
  projectId: UUID
)(implicit
  ioRuntime: IORuntime
) {

  private val projectVar = Var(Option.empty[FindProjectResp])
  private val milestonesVar = Var(Seq.empty[(FindMilestoneResp, Seq[FindTaskRespFull])])
  private val summariesVar = Var(Map.empty[UUID, Seq[FindMilestoneSummaryResp]])
  private val stepsVar = Var(Map.empty[UUID, Seq[FindMilestoneStepResp]])
  private val allMilestonesVar = Var(Seq.empty[FindMilestoneResp])

  private def allStepsNow(): Seq[FindMilestoneStepResp] = stepsVar.now().values.flatten.toSeq
  private val timeboxesVar = Var(Seq.empty[(FindTimeboxResp, Seq[FindTaskRespFull])])
  private val allStatusesVar = Var(Seq.empty[FindTaskStatusResp])
  private val inFlightVar = Var(Seq.empty[(FindTaskStatusResp, Seq[FindTaskRespFull])])

  private def loaded[A](call: TgRespIO[A])(onSuccess: A => Unit): IO[Unit] =
    call.map {
      case Left(failure)  => println(failure)
      case Right(success) => onSuccess(success.body.get)
    }

  /** The tasks of each parent, loaded one parent after the other; a failure leaves the parent without tasks. */
  private def withTasks[P](
    parents: Seq[P]
  )(tasksOf: P => TgRespIO[Seq[FindTaskRespFull]]): IO[Seq[(P, Seq[FindTaskRespFull])]] =
    parents.toList.traverse { parent =>
      tasksOf(parent).map(_.fold(_ => parent -> Seq.empty, success => parent -> success.body.getOrElse(Seq.empty)))
    }

  private def loadMilestones(): IO[Unit] =
    PaginatedLoader
      .loadAll(
        milestoneService.findByProjectId(projectId, MilestoneFilter(statuses = List(MilestoneStatus.InProgress)), _)
      )
      .flatMap {
        case Left(failure) => IO.println(failure)
        case Right(success) =>
          withTasks(success.body.getOrElse(Seq.empty).sortBy(_.dueDate.toEpochDay))(milestone =>
            taskService.findAllByMilestone(projectId, milestone.id)
          ).map(milestonesVar.set)
      }

  /** The summaries of each active milestone, newest period first; a failure leaves the milestone without summaries. */
  private def loadSummaries(): IO[Unit] =
    milestonesVar
      .now()
      .map(_._1)
      .toList
      .traverse { milestone =>
        milestoneSummaryService.findAllByMilestoneId(milestone.id).map { response =>
          val summaries = response.fold(_ => Seq.empty, _.body.getOrElse(Seq.empty))
          milestone.id -> summaries.sortBy(_.startDate.toEpochDay)(Ordering[Long].reverse)
        }
      }
      .map(loaded => summariesVar.set(loaded.toMap))

  /** The steps of the milestones of the project by milestone, by stage and then by start date; a failure leaves the
    * milestones without bars.
    */
  private def loadSteps(): IO[Unit] =
    milestoneStepService.findByProjectId(projectId).map { response =>
      val steps = response.fold(_ => Seq.empty, _.body.getOrElse(Seq.empty))
      stepsVar.set(
        steps.groupBy(_.milestoneId).view.mapValues(_.sortBy(step => (step.position, step.startDate.toEpochDay))).toMap
      )
    }

  /** Every milestone of the project, to name the milestone of a task that is not in an active one. */
  private def loadAllMilestones(): IO[Unit] =
    PaginatedLoader.loadAll(milestoneService.findByProjectId(projectId, MilestoneFilter.empty, _)).flatMap {
      case Left(failure)  => IO.println(failure)
      case Right(success) => IO(allMilestonesVar.set(success.body.getOrElse(Seq.empty)))
    }

  private def loadTimeboxes(): IO[Unit] =
    PaginatedLoader.loadAll(timeboxService.findByProjectId(projectId, _)).flatMap {
      case Left(failure) => IO.println(failure)
      case Right(success) =>
        withTasks(ProjectHomeStats.activeTimeboxes(success.body.getOrElse(Seq.empty), tgClock.currentDate()))(timebox =>
          taskService.findAllByTimebox(projectId, timebox.id)
        ).map(timeboxesVar.set)
    }

  private def loadInFlightTasks(): IO[Unit] =
    taskStatusService.findAllByProjectId(projectId).flatMap {
      case Left(failure) => IO.println(failure)
      case Right(success) =>
        allStatusesVar.set(success.body.getOrElse(Seq.empty))
        val statuses = ProjectHomeStats.inFlightStatuses(success.body.getOrElse(Seq.empty))
        if (statuses.isEmpty) IO.unit
        else
          PaginatedLoader
            .loadAll(taskService.findByProjectId(projectId, TaskFilter(statusIds = statuses.map(_.id).toList), _))
            .flatMap {
              case Left(failure) => IO.println(failure)
              case Right(tasks) =>
                IO(inFlightVar.set(ProjectHomeStats.tasksByStatus(statuses, tasks.body.getOrElse(Seq.empty))))
            }
    }

  // One spinner for the whole page, so it stays until the last part is loaded.
  spinnerService
    .runWithSpinner(
      for {
        _ <- loaded(projectService.findById(projectId))(project => projectVar.set(Some(project)))
        _ <- loadAllMilestones()
        _ <- loadMilestones()
        _ <- loadSummaries()
        _ <- if (TimeboxUi.visible) loadTimeboxes() else IO.unit
        _ <- loadSteps()
        _ <- loadInFlightTasks()
      } yield ()
    )
    .unsafeRunAndForget()

  private val milestoneTabs = new MilestoneTabs(tgDateFormater, tgMarkdown)

  private val projectInfoCard = new ProjectInfoCard(router, tgMarkdown)

  private def card(title: String, content: HtmlElement): HtmlElement =
    card(TgCard.CardHeader.plainText(title, TgCard.CardHeaderSize.H3), content)

  private def card(header: TgCard.CardHeader, content: HtmlElement): HtmlElement =
    TgCard
      .headerNoFooter(header = header, body = TgCard.HtmlCardContent(content))
      .element
      .amend(cls("mb-4"))

  private def pageLink(text: String, page: FrontendPage): HtmlElement =
    a(cls("text-fg-brand hover:underline cursor-pointer"), text, router.navigateTo(page))

  private def emptyNote(text: String): HtmlElement = div(cls("text-body"), text)

  private def milestoneRow(milestone: FindMilestoneResp, tasks: Seq[FindTaskRespFull]): HtmlElement = {
    val statuses = TaskStatusesState(allStatusesVar.now()).taskStatusesSorted
    val expanded = milestoneExpandStore.isExpanded(milestone.id)
    val content = milestoneTabs(
      MilestoneTaskRows(tasks, statuses, tgClock.currentDate(), workDays),
      summariesVar.signal.map(_.getOrElse(milestone.id, Seq.empty)),
      Val(workDays),
      steps = Some(
        new MilestoneStepsGraphComponent(
          stepsVar.signal.map(_.getOrElse(milestone.id, Seq.empty)),
          onOpenStep = Some(stepId => router.route(EditMilestoneStepPage(projectId, stepId)))
        ).element
      )
    )
    div(
      cls("mb-4 p-4 border border-default-medium rounded-base shadow-md"),
      milestoneHeader(milestone, tasks, expanded),
      div(cls("mt-3"), cls("hidden") <-- expanded.map(!_), content)
    )
  }

  /** The one line a closed milestone shows: its name and due date, then how far it is. A click anywhere on it, apart
    * from the name, opens or closes the milestone.
    */
  private def milestoneHeader(
    milestone: FindMilestoneResp,
    tasks: Seq[FindTaskRespFull],
    expanded: Signal[Boolean]
  ): HtmlElement = {
    val progress = TimeboxReviewStats.tasksProgress(tasks)
    val estimation = MilestoneEstimation.estimate(tasks, tgClock.currentDate(), milestone.dueDate, workDays)
    val daysLeft = TeamDailyTaskBadges.daysLeft(milestone.dueDate, tgClock.currentDate(), workDays)
    div(
      cls("flex flex-wrap items-center justify-between gap-2 cursor-pointer"),
      onClick.mapToUnit --> (_ => milestoneExpandStore.toggle(milestone.id)),
      div(
        cls("flex flex-wrap items-center gap-2"),
        // the click of the button reaches the header, which toggles
        button(
          typ("button"),
          cls("text-body hover:text-fg-brand cursor-pointer rounded-base"),
          aria.label(s"Show ${milestone.name}"),
          aria.expanded <-- expanded,
          child <-- expanded.map(open =>
            if (open) TgIcons.chevronDownIcon("w-4 h-4") else TgIcons.chevronRightIcon("w-4 h-4")
          )
        ),
        pageLink(milestone.name, MilestoneReviewPage(projectId, milestone.id))
          .amend(onClick.stopPropagation --> (_ => ())),
        TgBadge(text = tgDateFormater.asDueDate(milestone.dueDate), color = TgBadgeColor.Gray, bordered = true).element
      ),
      div(
        cls("flex flex-wrap items-center gap-2 text-sm text-body"),
        span(s"${progress.done} / ${progress.total} tasks"),
        div(
          cls("w-32"),
          TgProgressComponent(value = progress.done, max = progress.total, color = TgProgressColor.Success).element
        ),
        TgBadge(text = daysLeft.text, color = daysLeft.color, bordered = true).element,
        TgBadge(text = estimation.label, color = estimation.color, bordered = true).element
      )
    )
  }

  private def timeboxRow(timebox: FindTimeboxResp, tasks: Seq[FindTaskRespFull]): HtmlElement = {
    val version = timebox.latestVersion
    val gantt = new TimeboxReviewGanttComponent(
      Val(tasks),
      Val(workDays),
      Val(Some((version.startDate, version.endDate))),
      Val(projectVar.now().map(_.members.map(_.id)).getOrElse(Seq.empty)),
      Val(allMilestonesVar.now()),
      Val(allStepsNow()),
      tgDateFormater,
      tgMarkdown,
      router,
      tgClock
    )
    div(
      cls("mb-4 p-4 border border-default-medium rounded-base shadow-md"),
      div(
        cls("mb-3"),
        pageLink(
          s"${DateEmoji.Start} ${tgDateFormater.asAmericanDate(version.startDate)} - ${DateEmoji.End} ${tgDateFormater
              .asAmericanDate(version.endDate)}",
          TimeboxReviewPage(projectId, timebox.id)
        ),
        version.description
          .filter(_.nonEmpty)
          .map(description => tgMarkdown.toLaminarDiv(description).amend(cls("mt-1")))
      ),
      gantt.element,
      gantt.detailElement
    )
  }

  private def workDays: Set[DayOfWeek] =
    projectVar
      .now()
      .map(_.workDays.map(DayOfWeek.of))
      .filter(_.nonEmpty)
      .getOrElse(WorkDayCalendar.DefaultWorkDays)

  private val selectedTabVar = Var(ProjectHomeComponent.GeneralTabId)

  private def previewTask(task: FindTaskRespFull): Unit =
    modalFactory.previewModal(
      new TaskPreviewComponent(
        task,
        workDays,
        router,
        tgDateFormater,
        tgMarkdown,
        tgClock,
        showName = true,
        allMilestonesVar.now(),
        allStepsNow()
      ).element,
      title = "Task preview",
      maxWidthCls = "max-w-[112rem]"
    )

  private def activeTasks(tasks: Seq[FindTaskRespFull], config: ActiveTasksConfig): HtmlElement =
    new ActiveTasksComponent(
      router,
      tgDateFormater,
      tgClock,
      allMilestonesVar.now(),
      allStepsNow(),
      workDays,
      tasks,
      config,
      previewTask
    ).element

  private def sectionTitle(text: String, marginCls: String = "mb-2"): HtmlElement =
    div(cls("font-semibold text-heading"), cls(marginCls), text)

  private val sectionBorderCls = "p-4 border border-default-medium rounded-base shadow-md"

  private def generalSection[A](title: String, items: Seq[A], empty: String, bordered: Boolean = false)(
    render: A => HtmlElement
  ): HtmlElement =
    div(
      cls("mb-4"),
      cls(if (bordered) sectionBorderCls else ""),
      sectionTitle(title),
      if (items.isEmpty) Seq(emptyNote(empty)) else items.map(render)
    )

  private def generalPanel(
    milestones: Seq[(FindMilestoneResp, Seq[FindTaskRespFull])],
    timeboxes: Seq[(FindTimeboxResp, Seq[FindTaskRespFull])],
    inFlight: Seq[(FindTaskStatusResp, Seq[FindTaskRespFull])]
  ): HtmlElement =
    div(
      div(
        cls("mb-4"),
        cls(sectionBorderCls),
        sectionTitle("Active tasks", marginCls = "mb-4"),
        activeTasks(
          inFlight.flatMap(_._2),
          ActiveTasksConfig("No tasks in progress, testing, waiting, blocked, done or won't do.")
        )
      ),
      if (TimeboxUi.visible)
        generalSection("Active timeboxes", timeboxes, "No active timeboxes.", bordered = true)((timeboxRow _).tupled)
      else emptyNode,
      generalSection("Active Milestones", milestones, "No current work.")((milestoneRow _).tupled)
    )

  private def memberPanel(
    member: SearchAccountDto,
    milestones: Seq[(FindMilestoneResp, Seq[FindTaskRespFull])],
    inFlight: Seq[(FindTaskStatusResp, Seq[FindTaskRespFull])]
  ): HtmlElement = {
    val memberMilestones = ProjectHomeStats.milestonesOf(member, milestones)
    div(
      div(
        cls("mb-4"),
        cls(sectionBorderCls),
        sectionTitle("Active Tasks", marginCls = "mb-4"),
        activeTasks(
          ProjectHomeStats.inFlightOf(member, inFlight).flatMap(_._2),
          ActiveTasksConfig("Not working on any task.", showMember = false)
        )
      ),
      sectionTitle("Active Milestones"),
      div(
        if (memberMilestones.isEmpty) Seq(emptyNote("Not part of any active milestone."))
        else memberMilestones.map((milestoneRow _).tupled)
      )
    )
  }

  private def milestonePanel(milestone: FindMilestoneResp, tasks: Seq[FindTaskRespFull]): HtmlElement =
    div(
      div(
        cls("mb-4"),
        cls(sectionBorderCls),
        sectionTitle("Active Tasks", marginCls = "mb-4"),
        activeTasks(tasks, ActiveTasksConfig("No active tasks.", showMilestone = false))
      ),
      sectionTitle("Active Milestones"),
      milestoneRow(milestone, tasks)
    )

  private def memberTabId(member: SearchAccountDto): String = s"member-${member.id}"

  private def milestoneTabId(milestone: FindMilestoneResp): String = s"milestone-${milestone.id}"

  // The general and the member tabs in one row, the milestones under them; both rows share the selection, so it is
  // put back on the general tab when a reload takes the selected tab away.
  private def activityTabs(
    members: Seq[SearchAccountDto],
    milestones: Seq[(FindMilestoneResp, Seq[FindTaskRespFull])],
    timeboxes: Seq[(FindTimeboxResp, Seq[FindTaskRespFull])],
    inFlight: Seq[(FindTaskStatusResp, Seq[FindTaskRespFull])]
  ): HtmlElement = {
    val memberTabList =
      TgTab(ProjectHomeComponent.GeneralTabId, "General", generalPanel(milestones, timeboxes, inFlight)) +:
        members.sortBy(_.fullName).map { member =>
          TgTab(
            memberTabId(member),
            member.fullName,
            memberPanel(member, milestones, inFlight),
            icon = Some(TgIcons.userIcon)
          )
        }
    val milestoneTabList = milestones.map { case (milestone, tasks) =>
      TgTab(milestoneTabId(milestone), milestone.name, milestonePanel(milestone, tasks))
    }
    val memberTabs = new TgTabs(memberTabList, selectedTabVar)
    val milestoneRowTabs = Option.when(milestoneTabList.nonEmpty)(new TgTabs(milestoneTabList, selectedTabVar))
    val selectableIds = (memberTabList ++ milestoneTabList).map(_.id).toSet
    div(
      onMountCallback(_ =>
        if (!selectableIds.contains(selectedTabVar.now())) selectedTabVar.set(ProjectHomeComponent.GeneralTabId)
      ),
      memberTabs.tabBar,
      milestoneRowTabs.map(row => div(div(cls("mt-3 mb-1 text-sm text-body"), "Milestones"), row.tabBar)),
      memberTabs.panels,
      milestoneRowTabs.toSeq.flatMap(_.panels)
    )
  }

  val element: HtmlElement =
    div(
      child.maybe <-- projectVar.signal.map(_.map(projectInfoCard.element(_, ProjectTitle.PlainText))),
      card(
        "Current work",
        div(
          child <-- projectVar.signal
            .combineWith(
              milestonesVar.signal,
              timeboxesVar.signal,
              inFlightVar.signal,
              allMilestonesVar.signal,
              allStatusesVar.signal
            )
            .map { case (project, milestones, timeboxes, inFlight, _, _) =>
              activityTabs(project.map(_.members).getOrElse(Seq.empty), milestones, timeboxes, inFlight)
            }
        )
      )
    )
}

object ProjectHomeComponent {
  val GeneralTabId = "general"
}
