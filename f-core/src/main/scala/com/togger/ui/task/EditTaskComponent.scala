package com.togger.ui.task

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import cats.implicits._
import com.raquo.laminar.api.L._
import com.togger.common._
import com.togger.components.button.TgHtmlButton
import com.togger.dto._
import com.togger.markdown.TgMarkdown
import com.togger.routes.FrontendPage
import com.togger.routes.Pages
import com.togger.routes.TgRouter
import com.togger.task.TaskPriority
import com.togger.toast.ToastMessages
import com.togger.ui.auth.AccountService
import com.togger.ui.auth.TgCard
import com.togger.ui.auth.TgInput.TgInputSyntax
import com.togger.ui.auth.TgInput.tgInputStyle
import com.togger.ui.auth.TgInputType
import com.togger.ui.components.TaskStatusBadgeColor.TaskStatusBadgeColorOps
import com.togger.ui.components._
import com.togger.ui.components.wysiwyg.WYSIWYGTextEditorSplit.WYSIWYGTextEditorSplitSyntax
import com.togger.ui.localstorage.LocalStorage
import com.togger.ui.logentry.LogEntryComponent
import com.togger.ui.logentry.LogEntryDraft
import com.togger.ui.logentry.LogEntryDraftStore
import com.togger.ui.logentry.LogEntryForm
import com.togger.ui.milestone.MilestoneFeService
import com.togger.ui.milestone.MilestoneStepFeService
import com.togger.ui.milestone.MilestoneStepLabels
import com.togger.ui.milestone.MilestoneSummaryRangeCalendar
import com.togger.ui.modal.ModalFactory
import com.togger.ui.modal.ModalStyles
import com.togger.ui.modal.PlainModalVariant
import com.togger.ui.modal.PlainTextModalMessage
import com.togger.ui.project.ProjectService
import com.togger.ui.slacker.SlackerMissingDays
import com.togger.ui.slacker.SlackerScope
import com.togger.ui.spinner.SpinnerService
import com.togger.ui.task.bulk.BulkTask
import com.togger.ui.toast.Toast
import com.togger.util.FrontendMacros.selectorAndUpdaterMacro
import org.scalajs.dom

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID
import scala.util.Try

case class LogEntryPanelState(
  newEntryComponent: Option[LogEntryComponent] = None,
  logEntryComponents: Seq[(LocalDate, LogEntryComponent)] = Seq.empty,
  calendarComponent: Option[LogEntryCalendarComponent] = None
)

case class EditTaskForm(
  taskId: UUID,
  projectId: UUID,
  name: String = "",
  description: String = "",
  createBy: UUID = TgIds.UNASSIGNED_UUID,
  endDate: String = "",
  archived: Boolean = false
)

object EditTaskComponent {

  /** The unsaved log entry forms (keyed by entry id, `None` for the new one) of a task page that is reloading itself.
    * In memory only, so after a browser reload or a restart the stored drafts are offered instead.
    */
  private var carried = Map.empty[UUID, Map[Option[UUID], LogEntryDraft]]

  private def carryLogEntries(taskId: UUID, drafts: Map[Option[UUID], LogEntryDraft]): Unit =
    carried = carried.updated(taskId, drafts)

  private def takeCarriedLogEntries(taskId: UUID): Map[Option[UUID], LogEntryDraft] = {
    val drafts = carried.getOrElse(taskId, Map.empty[Option[UUID], LogEntryDraft])
    carried -= taskId
    drafts
  }
}

class EditTaskComponent(
  taskId: UUID,
  projectId: UUID,
  taskService: TaskFeService,
  taskStatusFeService: TaskStatusFeService,
  taskLabelFeService: TaskLabelFeService,
  milestoneService: MilestoneFeService,
  milestoneStepService: MilestoneStepFeService,
  spinnerService: SpinnerService,
  tgClock: TgClock,
  accountService: AccountService,
  projectService: ProjectService,
  router: TgRouter[FrontendPage],
  localStorage: LocalStorage,
  val toast: Toast,
  tgMarkdown: TgMarkdown,
  createSlacker: (SlackerScope, () => Unit, () => Unit) => HtmlElement,
  modalFactory: ModalFactory
)(implicit ioRuntime: IORuntime)
    extends ToastMessages {

  val formState = Var(EditTaskForm(taskId = taskId, projectId = projectId))

  /** The description typed but not yet saved, kept per task so a refresh or leaving the page doesn't lose it. */
  private val draftStore = accountService.get.map(account =>
    new TaskDescriptionDraftStore(localStorage, account.id, TaskDescriptionDraftStore.EditScope, Some(taskId))
  )

  /** A stored description that differs from the saved one, waiting for the user to restore or discard it. */
  private val draftOfferVar = Var(Option.empty[String])

  /** Off until the task is loaded and an offered draft is answered, so the loaded text can't overwrite the draft. */
  private val savingDraft = Var(false)

  private def saveDraft(): Unit =
    if (savingDraft.now()) {
      val text = formState.now().description
      if (savedDetails.now().exists(_._2 == text)) draftStore.foreach(_.clear())
      else draftStore.foreach(_.save(text))
    }

  private def offerDraftOf(saved: String): Unit =
    TaskDescriptionDraftStore.offered(draftStore.flatMap(_.load()), saved) match {
      case Some(draft) => draftOfferVar.set(Some(draft))
      case None =>
        draftStore.foreach(_.clear())
        savingDraft.set(true)
    }

  private def restoreDraft(draft: String): Unit = {
    formState.update(_.copy(description = draft))
    draftOfferVar.set(None)
    savingDraft.set(true)
    saveDraft()
  }

  private def discardDraft(): Unit = {
    draftStore.foreach(_.clear())
    draftOfferVar.set(None)
    savingDraft.set(true)
  }

  private def draftOfferNote(draft: String): HtmlElement =
    DraftOfferNote(
      message = "An unsaved description from an earlier edit was found.",
      text = draft,
      discardQuestion = "Discard the unsaved description?",
      modalFactory = modalFactory,
      onRestore = () => restoreDraft(draft),
      onDiscard = () => discardDraft()
    )

  private val linksSection = new TaskLinksSection
  val linksVar: Var[Seq[TaskLinkComponent]] = linksSection.linksVar
  val logEntryPanelVar: Var[LogEntryPanelState] = Var(LogEntryPanelState())
  val workDaysVar = Var(Set.empty[DayOfWeek])
  // whether the saved task is closed (a closing status and an end date); unsaved edits do not change it
  private val closedVar = Var(false)
  private val calendarSelectedDay = Var(Option.empty[LocalDate])
  // the start and end date the backend has; the log entry date pickers read them each time they open
  private val savedTaskDates = Var((tgClock.currentDate(), Option.empty[LocalDate]))

  private val tgDateFormater = new TgDateFormater

  private val carriedLogEntries = EditTaskComponent.takeCarriedLogEntries(taskId)

  /** Reloads the page after a task update; what was typed in the log entry forms goes back without asking. */
  private def reloadKeepingLogEntries(): Unit = {
    val panel = logEntryPanelVar.now()
    val components = panel.newEntryComponent.toSeq ++ panel.logEntryComponents.map(_._2)
    EditTaskComponent.carryLogEntries(
      taskId,
      components.flatMap(component => component.unsavedDraft().map(component.entryId -> _)).toMap
    )
    router.refresh()
  }

  private def logEntryDraftStore(entryId: Option[UUID]): Option[LogEntryDraftStore] =
    accountService.get.map(account => new LogEntryDraftStore(localStorage, account.id, taskId, entryId))

  private val ArchiveButtonCls =
    "text-fg-warning bg-warning-soft border border-warning-subtle hover:bg-warning-medium focus:ring-4 " +
      "focus:ring-warning-subtle font-medium leading-5 rounded-base text-xs px-3 py-1.5 focus:outline-none"
  private val DeleteButtonCls =
    "text-fg-danger-strong bg-danger-soft border border-danger-subtle hover:bg-danger-medium focus:ring-4 " +
      "focus:ring-danger-subtle font-medium leading-5 rounded-base text-xs px-3 py-1.5 focus:outline-none"
  private val UnarchiveButtonCls =
    "text-white bg-brand border border-transparent hover:bg-brand-strong focus:ring-4 focus:ring-brand-medium " +
      "font-medium leading-5 rounded-base text-xs px-3 py-1.5 focus:outline-none"

  private val badges = new TaskFormBadges(
    BulkTask(
      key = taskId,
      name = "",
      priority = TaskPriority.Medium,
      statusId = None,
      startDate = tgClock.currentDate(),
      dueDate = tgClock.currentDate(),
      endDate = None,
      assigneeId = None,
      labelIds = Set.empty,
      milestoneStepId = None,
      dueDateManual = true
    ),
    tgClock,
    Some(
      TaskProgressComponent
        .fromDescription(formState.signal.map(_.description), ringSizeCls = "w-3 h-3", textSizeCls = "text-xs")
        .element
    ),
    onClosingChosen = statusId => openCloseDialog(Some(statusId))
  )

  spinnerService
    .runWithSpinner {
      // fetched first, not in parallel with the rest -- `logEntryComponents`/`calendarComponent` below are
      // constructed from a plain `Set[DayOfWeek]` snapshot of `workDaysVar`, not a reactive signal, so they need
      // it to already be resolved by the time they're built.
      projectService
        .findById(projectId)
        .map(
          _.fold(
            e => println(e),
            success => {
              val workDays = success.body.get.workDays.map(DayOfWeek.of)
              workDaysVar.set(workDays)
              badges.setWorkDays(workDays)
            }
          )
        )
        .flatMap { _ =>
          val statusesAndTaskCall: IO[Unit] =
            // The status picker offers every status, read page by page (bounded by PaginatedLoader).
            taskStatusFeService
              .findAllByProjectId(projectId)
              .map(response => response.map(success => badges.setStatuses(success.body.get)))
              .flatMap(_ =>
                taskService
                  .findTaskById(taskId)
                  .map(
                    _.fold(
                      error => modalFactory.alertModal("Oops an error: " + error, "Error", PlainModalVariant.Danger),
                      success => {
                        val dto = success.body.get
                        formState.set(
                          EditTaskForm(
                            taskId = dto.task.id,
                            projectId = dto.task.projectId,
                            name = dto.task.name,
                            description = dto.task.description,
                            createBy = dto.task.createdBy,
                            endDate = dto.task.endDate.map(_.toString).getOrElse(""),
                            archived = dto.task.archived
                          )
                        )
                        badges.taskVar.set(
                          BulkTask(
                            key = dto.task.id,
                            name = dto.task.name,
                            priority = dto.task.priority,
                            statusId = Some(dto.task.taskStatusId),
                            startDate = dto.task.startDate,
                            dueDate = dto.task.dueDate,
                            endDate = dto.task.endDate,
                            assigneeId = dto.task.assignedTo,
                            labelIds = dto.task.taskLabelIds.toSet,
                            milestoneStepId = dto.task.milestoneStepId,
                            dueDateManual = true
                          )
                        )
                        linksVar.set(
                          dto.links.map(linkDto => new TaskLinkComponent(Some(TaskLinkFormData.fromResp(linkDto))))
                        )
                        rememberSaved()
                        offerDraftOf(dto.task.description)
                        closedVar.set(
                          dto.task.endDate.isDefined &&
                            TaskClose
                              .closingStatuses(badges.lookupsNow().statuses)
                              .exists(_.id == dto.task.taskStatusId)
                        )

                        savedTaskDates.set((dto.task.startDate, dto.task.endDate))
                        def dateOf(logEntry: LogEntryDto) = logEntry.logDate
                        val allLogEntryDates =
                          dto.logEntries.map(logEntry => dateOf(logEntry) -> logEntry.status).toMap

                        val logEntryComponents =
                          dto.logEntries
                            .sortBy(_.createdAt)
                            .reverse
                            .map(logEntry =>
                              dateOf(logEntry) -> new LogEntryComponent(
                                LogEntryForm.fromDto(logEntry),
                                taskService,
                                spinnerService,
                                accountService,
                                tgClock,
                                router,
                                toast,
                                modalFactory,
                                tgMarkdown,
                                () => savedTaskDates.now(),
                                (allLogEntryDates - dateOf(logEntry)),
                                workDaysVar.now(),
                                logEntryDraftStore(Some(logEntry.id)),
                                carriedLogEntries.get(Some(logEntry.id))
                              )
                            )

                        val newEntryComponent =
                          new LogEntryComponent(
                            LogEntryForm.default(dto.task.id, tgClock),
                            taskService,
                            spinnerService,
                            accountService,
                            tgClock,
                            router,
                            toast,
                            modalFactory,
                            tgMarkdown,
                            () => savedTaskDates.now(),
                            allLogEntryDates,
                            workDaysVar.now(),
                            logEntryDraftStore(None),
                            carriedLogEntries.get(None)
                          )

                        calendarSelectedDay
                          .set(LogEntryCalendarComponent.lastCalendarDay(dto.logEntries, workDaysVar.now()))
                        val calendarComponent = new LogEntryCalendarComponent(
                          dto.logEntries,
                          tgDateFormater,
                          workDaysVar.now(),
                          calendarSelectedDay
                        )
                        logEntryPanelVar.set(
                          LogEntryPanelState(
                            newEntryComponent = Some(newEntryComponent),
                            logEntryComponents = logEntryComponents,
                            calendarComponent = Some(calendarComponent)
                          )
                        )
                      }
                    )
                  )
              )

          // The assignee picker offers every member, read page by page (bounded by PaginatedLoader).
          val membersCall: IO[Either[TgJsonFailure, TgJsonSuccess[Seq[SearchAccountDto]]]] =
            projectService.findAllMembers(projectId)

          // The label picker offers every label, read page by page (bounded by PaginatedLoader).
          val labelsCall: IO[Either[TgJsonFailure, TgJsonSuccess[Seq[FindTaskLabelResp]]]] =
            taskLabelFeService.findAllByProjectId(projectId)

          // The milestone picker offers every milestone, read page by page (bounded by PaginatedLoader).
          val milestonesCall: IO[Either[TgJsonFailure, TgJsonSuccess[Seq[FindMilestoneResp]]]] =
            milestoneService.findAllByProjectId(projectId)

          // The step picker offers the steps of every milestone of the project.
          val stepsCall: IO[Either[TgJsonFailure, TgJsonSuccess[List[FindMilestoneStepResp]]]] =
            milestoneStepService.findByProjectId(projectId)

          (statusesAndTaskCall, membersCall, labelsCall, milestonesCall, stepsCall).parMapN {
            (_, membersEither, labelsEither, milestonesEither, stepsEither) =>
              val _ = membersEither.map(success => badges.setMembers(success.body.get))
              val _ = labelsEither.map(success => badges.setLabels(success.body.get))
              milestonesEither.map { success =>
                badges.setMilestones(success.body.get)
                stepsEither.map(steps => badges.setSteps(MilestoneStepLabels.ordered(steps.body.get, success.body.get)))
              }
          }
        }
    }
    .unsafeRunAndForget()

  private def updateRequest(
    form: EditTaskForm,
    linkComponents: Seq[TaskLinkComponent],
    edited: BulkTask,
    statusId: UUID,
    endDate: Option[LocalDate]
  ): UpdateTaskReq = {
    val now = tgClock.currentInstant

    val (linksToCreate, linksToUpdate) = linkComponents.partition(_.formState.now().id.isEmpty)

    UpdateTaskReq(
      task = UpdateTaskReq1(
        id = form.taskId,
        projectId = form.projectId,
        name = form.name,
        description = form.description,
        assignedTo = edited.assigneeId,
        createdBy = form.createBy,
        taskStatusId = statusId,
        createdAt = now,
        updatedAt = now,
        priority = edited.priority,
        milestoneStepId = edited.milestoneStepId,
        startDate = Some(edited.startDate),
        dueDate = Some(edited.dueDate),
        endDate = endDate,
        taskLabelIds = edited.labelIds.toSeq,
        archived = form.archived
      ),
      linksForUpdate = linksToUpdate.map { linkComponent =>
        val linkForm = linkComponent.formState.now()
        UpdateLinkReq(
          id = linkForm.id.get,
          name = linkForm.name,
          url = linkForm.url
        )
      },
      linksToCreate = linksToCreate.map { linkComponent =>
        val linkForm = linkComponent.formState.now()
        CreateLinkReq(
          name = linkForm.name,
          url = linkForm.url
        )
      },
      linksToDelete = linksSection.linksToDelete.now().toSeq
    )
  }

  val submitter = Observer[(EditTaskForm, Seq[TaskLinkComponent], BulkTask)] { case (form, linkComponents, edited) =>
    val dto = updateRequest(
      form,
      linkComponents,
      edited,
      edited.statusId.get,
      if (form.endDate.isEmpty) None else Some(LocalDate.parse(form.endDate))
    )
    spinnerService
      .runWithSpinner(sendUpdate(dto))
      // reloaded so everything on the page shows what was saved, new links with their ids
      .toastMessageCodeBlock("Task updated successfully")(reloadKeepingLogEntries())
      .unsafeRunAndForget()
  }

  // ---- close

  private val closeDialogOpen = Var(false)
  private val closeStatusId = Var(Option.empty[UUID])

  private def closingStatuses: Seq[FindTaskStatusResp] = TaskClose.closingStatuses(badges.lookupsNow().statuses)

  private def openCloseDialog(preferred: Option[UUID]): Unit = {
    closeStatusId.set(preferred.orElse(closingStatuses.headOption.map(_.id)))
    closeStatusPopupOpen.set(false)
    closeDialogOpen.set(true)
  }
  private val closeEndDate = Var(tgClock.currentDate().toString)
  private val slackerVar: Var[Option[HtmlElement]] = Var(None)

  private def closeEndDateErrors: Signal[Seq[String]] =
    closeEndDate.signal.combineWith(badges.taskVar.signal, workDaysVar.signal).map { case (picked, task, workDays) =>
      TaskClose.endDateErrors(Try(LocalDate.parse(picked)).toOption, task.startDate, workDays)
    }

  private def closeTask(endDate: LocalDate): Unit =
    closeStatusId.now().fold(toast.error("This project has no Done or Won't do status")) { statusId =>
      val dto = updateRequest(formState.now(), linksVar.now(), badges.taskVar.now(), statusId, Some(endDate))
      spinnerService
        .runWithSpinner(sendUpdate(dto))
        .toastMessageCodeBlock("Task closed")(router.refresh())
        .unsafeRunAndForget()
    }

  private def openSlacker(endDate: LocalDate): Unit = {
    val close = () => slackerVar.set(None)
    slackerVar.set(
      Some(createSlacker(SlackerScope(taskId, projectId, endDate), close, () => closeTask(endDate)))
    )
  }

  /** Closes the task at once when every work day up to the end date has a log entry, else lets the user fill in the
    * missing ones in the slacker first.
    */
  private def requestClose(endDate: LocalDate): Unit =
    spinnerService
      .runWithSpinner(taskService.findTaskById(taskId))
      .flatMap(
        _.fold(
          error => IO(toast.error(error)),
          success =>
            IO {
              val task = success.body.get
              val missing = SlackerMissingDays.of(
                task.logEntries.map(_.logDate),
                task.task.startDate,
                endDate,
                workDaysVar.now()
              )
              closeDialogOpen.set(false)
              if (missing.isEmpty) closeTask(endDate) else openSlacker(endDate)
            }
        )
      )
      .unsafeRunAndForget()

  private val closePickerOpen = Var(false)

  private def closePicker: HtmlElement = {
    val picked = Try(LocalDate.parse(closeEndDate.now())).getOrElse(tgClock.currentDate())
    CalendarPickerPopup(
      initialMonth = picked,
      today = tgClock.currentDate(),
      tgDateFormater = tgDateFormater,
      selected = Some(picked),
      minDate = Some(badges.taskVar.now().startDate),
      isDisabled = day => !workDaysVar.now().contains(day.getDayOfWeek),
      onPick = day => closeEndDate.set(day.toString),
      onClose = () => closePickerOpen.set(false)
    ).element
  }

  private val closeEndDateField: HtmlElement =
    div(
      cls("relative"),
      input(
        typ("text"),
        readOnly(true),
        cls(tgInputStyle),
        cls("cursor-pointer"),
        cls("ring-2 ring-blue-500") <-- closePickerOpen.signal,
        aria.label("End date"),
        value <-- closeEndDate.signal.map(raw =>
          Try(LocalDate.parse(raw)).toOption.fold(raw)(date =>
            s"${DateEmoji.End} ${tgDateFormater.asAmericanDate(date)}"
          )
        ),
        // stopPropagation keeps this click from reaching the popup's own outside-click listener
        onClick.stopPropagation.mapToUnit --> (_ => closePickerOpen.update(!_))
      ),
      child.maybe <-- closePickerOpen.signal.map(Option.when(_)(closePicker))
    )

  private val closeStatusPopupOpen = Var(false)

  private def closeStatusOptions: Seq[QuickOption] =
    closingStatuses.map(status =>
      QuickOption(
        status.id.toString,
        status.badgeText,
        status.description,
        closeStatusId.now().contains(status.id),
        Some(status.badgeColor)
      )
    )

  private def closeStatusPopup: HtmlElement =
    QuickOptionsPopup(
      options = closeStatusOptions,
      onChoose = option => {
        closeStatusId.set(Try(UUID.fromString(option.id)).toOption)
        closeStatusPopupOpen.set(false)
      }
    ).element

  private def closeStatusField: HtmlElement =
    div(
      cls("relative"),
      label(cls("block mb-2.5 text-sm font-medium text-heading"), "Status"),
      button(
        typ("button"),
        cls(tgInputStyle),
        cls("flex items-center w-full text-left cursor-pointer"),
        cls("ring-2 ring-blue-500") <-- closeStatusPopupOpen.signal,
        aria.label("Status"),
        child <-- closeStatusId.signal.map(selected =>
          closingStatuses
            .find(status => selected.contains(status.id))
            .fold[HtmlElement](span("Select a status"))(status =>
              TgBadge(text = status.badgeText, color = status.badgeColor, bordered = true).element
            )
        ),
        // stopPropagation keeps this click from reaching the outside-click listener below
        onClick.stopPropagation.mapToUnit --> (_ => closeStatusPopupOpen.update(!_))
      ),
      child.maybe <-- closeStatusPopupOpen.signal.map(Option.when(_)(closeStatusPopup)),
      onMountBind(ctx =>
        documentEvents(_.onClick)
          .filter(event => !ctx.thisNode.ref.contains(event.target.asInstanceOf[dom.Node]))
          .mapToUnit --> (_ => closeStatusPopupOpen.set(false))
      )
    )

  private def closeDialog: HtmlElement =
    div(
      cls(ModalStyles.wrapperCls),
      ModalStyles.closeOnBackdropOrEscape(Observer(_ => closeDialogOpen.set(false))),
      div(
        cls(ModalStyles.contentBoxCls),
        cls("w-full max-w-sm"),
        h3(cls(ModalStyles.titleCls), cls("mb-4"), "Close task"),
        div(cls("mb-4"), closeStatusField),
        label(cls("block mb-2.5 text-sm font-medium text-heading"), "End date"),
        closeEndDateField,
        children <-- closeEndDateErrors.map(_.map(error => p(cls("mt-2 text-sm text-danger"), error))),
        div(
          cls(ModalStyles.footerCls),
          cls("justify-end mt-72"),
          button(
            typ("button"),
            cls(ModalStyles.secondaryButtonCls),
            "Cancel",
            onClick.mapToUnit --> (_ => closeDialogOpen.set(false))
          ),
          button(
            typ("button"),
            cls(ModalStyles.primaryButtonCls),
            cls("disabled:opacity-50 disabled:cursor-not-allowed"),
            disabled <-- closeEndDateErrors.map(_.nonEmpty),
            "Close task",
            onClick.mapToUnit --> (_ => Try(LocalDate.parse(closeEndDate.now())).foreach(requestClose))
          )
        )
      )
    )

  /** An update call that only flips the archived flag; the rest of the form goes along as the Update button sends it.
    */
  private def setArchived(archived: Boolean): Unit = {
    val form = formState.now()
    val edited = badges.taskVar.now()
    val dto = updateRequest(
      form.copy(archived = archived),
      linksVar.now(),
      edited,
      edited.statusId.get,
      Option.when(form.endDate.nonEmpty)(LocalDate.parse(form.endDate))
    )
    spinnerService
      .runWithSpinner(sendUpdate(dto))
      .toastMessageCodeBlock(if (archived) "Task archived" else "Task unarchived") {
        formState.update(_.copy(archived = archived))
        reloadKeepingLogEntries()
      }
      .unsafeRunAndForget()
  }

  // ---- unsaved changes

  private val savedDetails = Var(Option.empty[(String, String, BulkTask)])
  private val savedLinks = Var(Option.empty[Seq[TaskLinkFormData]])

  private val currentDetails: Signal[(String, String, BulkTask)] =
    formState.signal.combineWith(badges.taskVar.signal).map { case (form, task) => (form.name, form.description, task) }

  private def detailsDiffer(saved: Option[(String, String, BulkTask)], current: (String, String, BulkTask)): Boolean =
    saved.exists(_ != current)

  private def linksDiffer(saved: Option[Seq[TaskLinkFormData]], current: Seq[TaskLinkFormData]): Boolean =
    saved.exists(_ != current)

  private def hasUnsavedChanges(): Boolean = {
    val form = formState.now()
    detailsDiffer(savedDetails.now(), (form.name, form.description, badges.taskVar.now())) ||
    linksDiffer(savedLinks.now(), linksVar.now().map(_.formState.now()))
  }

  private val currentLinks: Signal[Seq[TaskLinkFormData]] =
    linksVar.signal.flatMapSwitch(components =>
      if (components.isEmpty) Val(Seq.empty) else Signal.sequence(components.map(_.formState.signal))
    )

  /** What the backend has now; the notes below compare the form against it. */
  private def rememberSaved(): Unit = {
    val form = formState.now()
    savedDetails.set(Some((form.name, form.description, badges.taskVar.now())))
    savedLinks.set(Some(linksVar.now().map(_.formState.now())))
  }

  private def changedNote(text: String, changed: Signal[Boolean]): Signal[Option[HtmlElement]] =
    changed.distinct.map(
      Option.when(_)(
        div(
          cls("px-2 py-1 mb-2 border-s-4 rounded-base bg-warning-soft border-warning-subtle text-fg-warning text-xs"),
          text
        )
      )
    )

  /** Held against every navigation away from the page: asks first when there is something that was not saved. */
  private val leaveGuard: (() => Unit) => Unit = proceed =>
    if (hasUnsavedChanges())
      modalFactory.plainModal(
        message = PlainTextModalMessage("You have unsaved changes. Leave this page without pressing Update?"),
        title = "Unsaved changes",
        variant = PlainModalVariant.Danger,
        confirmButtonMsg = "Leave without saving",
        cancelButtonMsg = "Stay"
      ) { close =>
        close()
        proceed()
      }
    else proceed()

  private val unsavedNotes: HtmlElement =
    div(
      child.maybe <-- changedNote(
        "The task details have changed. Press Update to save them.",
        savedDetails.signal.combineWith(currentDetails).map { case (saved, name, description, task) =>
          detailsDiffer(saved, (name, description, task))
        }
      ),
      child.maybe <-- changedNote(
        "The links have changed. Press Update to save them.",
        savedLinks.signal.combineWith(currentLinks).map { case (saved, current) => linksDiffer(saved, current) }
      )
    )

  private val archivedNote =
    div(
      cls("p-4 mb-4 border-s-4 rounded-base bg-warning-soft border-warning-subtle text-fg-warning text-sm"),
      "This task is archived."
    )

  private val archiveButton =
    button(
      typ("button"),
      child.text <-- formState.signal.map(_.archived).distinct.map(if (_) "Unarchive" else "Archive"),
      cls <-- formState.signal.map(_.archived).distinct.map(if (_) UnarchiveButtonCls else ArchiveButtonCls),
      onClick.mapToUnit --> (_ => setArchived(!formState.now().archived))
    )

  private def deleteTask(): Unit =
    modalFactory.plainModal(
      message = PlainTextModalMessage(s"Delete task '${formState.now().name}' and all its log entries and links?"),
      title = "Delete task",
      variant = PlainModalVariant.Danger,
      confirmButtonMsg = "Yes, delete it",
      cancelButtonMsg = "Cancel"
    ) { close =>
      spinnerService
        .runWithSpinner(taskService.deleteTask(taskId))
        .toastBackendMessageCodeBlock(router.forcePage(Pages.ShowAllTasksPage(projectId)))
        .unsafeRunAndForget()
      close()
    }

  private val deleteButton =
    button(
      typ("button"),
      cls(DeleteButtonCls),
      "Delete",
      onClick.mapToUnit --> (_ => deleteTask())
    )

  private val closeButton =
    button(
      typ("button"),
      cls(TgHtmlButton.tailwindExtraSmallButton),
      "Close",
      onClick.mapToUnit --> (_ => openCloseDialog(None))
    )

  private def reopenTask(): Unit =
    TaskClose
      .inProgressStatus(badges.lookupsNow().statuses)
      .fold(toast.error("This project has no In progress status")) { status =>
        val dto = updateRequest(formState.now(), linksVar.now(), badges.taskVar.now(), status.id, None)
        spinnerService
          .runWithSpinner(sendUpdate(dto))
          .toastMessageCodeBlock("Task reopened")(router.refresh())
          .unsafeRunAndForget()
      }

  private val reopenButton =
    button(
      typ("button"),
      cls(TgHtmlButton.tailwindExtraSmallButton),
      "Reopen",
      onClick.mapToUnit --> (_ => reopenTask())
    )

  /** The update call; what it was told to delete is gone once it went through. */
  private def sendUpdate(dto: UpdateTaskReq): IO[TgResponseTypes.TgResp[FindTaskResp]] =
    taskService
      .updateTask(dto)
      .flatTap(response =>
        IO(
          if (response.isRight) {
            linksSection.clearDeleted()
            dto.task.startDate.foreach(start => savedTaskDates.set((start, dto.task.endDate)))
            rememberSaved()
            draftStore.foreach(_.clear())
          }
        )
      )

  private val nameInput = formState.tgInputManualErrorLPSig(
    inputAndUpdater = selectorAndUpdaterMacro(_.name),
    errors = EventStream.empty,
    labelValue = "Task name",
    tgInputType = TgInputType.Text
  )

  private val descriptionEditor = formState.wysiwygSplitEditorSig(
    inputAndUpdater = selectorAndUpdaterMacro(_.description),
    labelValue = "Description",
    placeholderValue = "Describe the task",
    bannerSlot = draftOfferVar.signal.map(_.map(draftOfferNote))
  )

  private lazy val editTaskCard: HtmlElement =
    TgCard
      .headerNoFooter(
        header = TgCard.CardHeader.plainText("Edit task", TgCard.CardHeaderSize.H3),
        body = TgCard.HtmlCardContent(
          div(
            form(
              onSubmit.preventDefault
                .mapTo((formState.now(), linksVar.now(), badges.taskVar.now())) --> submitter,
              unsavedNotes,
              child.maybe <-- formState.signal.map(_.archived).distinct.map(Option.when(_)(archivedNote)),
              nameInput.htmlElement.amend(cls("mb-4 max-w-[60ch]")),
              div(
                cls("mb-4 flex flex-col gap-4"),
                badges.element,
                MilestoneSummaryRangeCalendar.element(
                  badges.taskVar.signal.map(task => task.startDate.toString -> task.dueDate.toString).distinct,
                  badges.workDaysSignal,
                  (start, due) => badges.taskVar.update(_.copy(startDate = start, dueDate = due, dueDateManual = true))
                )
              ),
              linksSection.element.amend(cls("mb-4")),
              descriptionEditor.htmlElement.amend(cls("mb-4")),
              div(
                cls("flex justify-end gap-2"),
                deleteButton,
                archiveButton,
                child.maybe <-- closedVar.signal.map(closed => Some(if (closed) reopenButton else closeButton)),
                TgHtmlButton.updateSmall(EventStream.fromValue(false))
              )
            )
          )
        )
      )
      .element

  val element =
    div(
      display.flex,
      flexDirection.column,
      alignItems.center,
      onMountUnmountCallback(_ => router.setLeaveGuard(leaveGuard), _ => router.clearLeaveGuard(leaveGuard)),
      formState.signal.map(_.description).distinct.changes --> Observer[String](_ => saveDraft()),
      onUnmountCallback { _ =>
        descriptionEditor.flush()
        saveDraft()
      },
      // the browser asks by itself when the tab is closed or reloaded
      windowEvents(_.onBeforeUnload).filter(_ => hasUnsavedChanges()) --> (event => {
        event.preventDefault()
        event.returnValue = ""
      }),
      child.maybe <-- closeDialogOpen.signal.map(Option.when(_)(closeDialog)),
      child.maybe <-- slackerVar.signal,
      div(
        cls("flex w-full flex-col items-start gap-8 mb-4"),
        editTaskCard.amend(cls("min-w-0")),
        // a container query, so the sidebar counts: the new entry and the log entries sit side by side only when
        // the page is wide enough for both, below that they are stacked
        div(
          cls("@container w-full min-w-0"),
          div(
            cls("flex w-full min-w-0 flex-col items-start gap-8 @7xl:flex-row"),
            child.maybe <-- logEntryPanelVar.signal.map(
              _.newEntryComponent.map(_.element.amend(cls("w-full @7xl:w-[44rem] @7xl:shrink-0")))
            ),
            child <-- logEntryPanelVar.signal.map(logEntriesCard)
          )
        )
      )
    )

  private val logDateAttr = dataAttr("log-date")

  /** Scrolls the pane to the first log entry of the day, within the pane only so the page itself stays where it is. */
  private def scrollToDay(pane: dom.html.Element, day: LocalDate): Unit =
    Option(pane.querySelector(s"[data-log-date='$day']")).foreach { entry =>
      pane.scrollTop = entry.getBoundingClientRect().top - pane.getBoundingClientRect().top + pane.scrollTop
    }

  /** The log entries on the left in a pane that scrolls and the calendar on the right outside of it, so the calendar
    * stays where it is; a click on a day of the calendar scrolls the pane to the entry of that day.
    */
  private def logEntriesCard(state: LogEntryPanelState): HtmlElement = {
    // the card that was clicked is already in view, the pane only scrolls for a day clicked in the calendar
    var scrollOnSelect = true
    def selectFromCard(day: LocalDate): Unit =
      if (!calendarSelectedDay.now().contains(day)) {
        scrollOnSelect = false
        calendarSelectedDay.set(Some(day))
      }
    val pane = div(
      // room around the cards for the ring of the selected one, which the scrolling pane would cut
      cls("max-h-[70vh] overflow-y-auto scroll-smooth p-1 pe-2"),
      if (state.logEntryComponents.isEmpty) p(cls("text-sm text-body-subtle"), "No log entries yet")
      else
        state.logEntryComponents.map { case (day, entry) =>
          div(
            logDateAttr := day.toString,
            cls("cursor-pointer rounded-base"),
            cls <-- calendarSelectedDay.signal.map(selected =>
              if (selected.contains(day)) "ring-2 ring-blue-400" else ""
            ),
            onClick.mapToUnit --> (_ => selectFromCard(day)),
            entry.element
          )
        }
    )
    // a click on the day that is already selected clears it, the day that was clicked is then the one before
    val clickedDays: EventStream[LocalDate] =
      calendarSelectedDay.signal.changes
        .scanLeft((Option.empty[LocalDate], Option.empty[LocalDate])) { case ((_, previous), next) =>
          (next.orElse(previous), next)
        }
        .changes
        .collect { case (Some(day), _) => day }
    div(
      cls("@container w-full min-w-0 flex-1"),
      clickedDays --> Observer[LocalDate] { day =>
        if (scrollOnSelect) scrollToDay(pane.ref, day)
        scrollOnSelect = true
      },
      // the calendar goes above the entries when the card is too narrow for both side by side
      div(
        cls("flex flex-col-reverse items-start gap-6 @6xl:flex-row"),
        div(
          cls("w-full min-w-0 @6xl:flex-1 bg-neutral-primary-soft p-6 border border-default rounded-base shadow-md"),
          h4(cls("text-lg font-semibold text-heading mb-2"), "Log entries"),
          pane
        ),
        div(
          cls(
            "w-full min-w-0 @6xl:w-fit shrink-0 @6xl:self-start bg-neutral-primary-soft p-6 border border-default rounded-base shadow-md"
          ),
          h4(cls("text-lg font-semibold text-heading mb-2"), "Calendar"),
          // stacked, the card is as wide as the log entries card and the calendar sits in its middle
          div(cls("flex justify-center"), state.calendarComponent.map(_.element).getOrElse(emptyNode))
        )
      )
    )
  }
}
