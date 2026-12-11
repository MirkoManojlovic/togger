package com.togger.ui.task.quick

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import cats.implicits._
import com.raquo.laminar.api.L._
import com.togger.common.DateRangeValidation
import com.togger.common.TgClock
import com.togger.common.WorkDayCalendar
import com.togger.components.button.TgHtmlButton
import com.togger.dto._
import com.togger.dto.organization.OrganizationProjectResp
import com.togger.routes.FrontendPage
import com.togger.routes.Pages.EditTaskPage
import com.togger.routes.TgRouter
import com.togger.task.TaskPriority
import com.togger.toast.ToastMessages
import com.togger.ui.auth.AccountService
import com.togger.ui.auth.TgInput.tgInputStyle
import com.togger.ui.components.TaskLabelBadgeColor.TaskLabelBadgeColorOps
import com.togger.ui.components.TaskPriorityBadgeColor.TaskPriorityBadgeColorOps
import com.togger.ui.components.TaskStatusBadgeColor.TaskStatusBadgeColorOps
import com.togger.ui.components._
import com.togger.ui.components.wysiwyg.WYSIWYGTextEditorSplit.WYSIWYGTextEditorSplitSyntax
import com.togger.ui.localstorage.LocalStorage
import com.togger.ui.milestone.MilestoneFeService
import com.togger.ui.milestone.MilestoneStepFeService
import com.togger.ui.milestone.MilestoneStepLabels
import com.togger.ui.modal.ModalFactory
import com.togger.ui.modal.ModalStyles
import com.togger.ui.modal.PlainTextModalMessage
import com.togger.ui.organization.OrganizationServiceFe
import com.togger.ui.organization.TgIcons
import com.togger.ui.project.ProjectService
import com.togger.ui.spinner.SpinnerService
import com.togger.ui.task.DateEmoji
import com.togger.ui.task._
import com.togger.ui.task.quick.QuickDropdown._
import com.togger.ui.tasktemplate.TaskTemplateFeService
import com.togger.ui.tasktemplate.TaskTemplatePicker
import com.togger.ui.tasktemplate.TaskTemplateSelection
import com.togger.ui.teamdaily.TeamDailyTaskBadges
import com.togger.ui.toast.Toast
import com.togger.util.FrontendMacros.selectorAndUpdaterMacro
import org.scalajs.dom

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID

/** A popup opened by clicking a badge, anchored `left` pixels from the badge row's left edge. */
case class BadgePopup(dropdown: QuickDropdown, left: Double)

/** What a date picker is built from. Its own case class so the picker is rebuilt only when one of these changes, not on
  * every keystroke in the name input.
  */
case class DatePickerRequest(dropdown: QuickDropdown, selected: LocalDate, minDate: Option[LocalDate])

case class QuickState(
  today: LocalDate,
  currentAccountId: Option[UUID] = None,
  rawInput: String = "",
  caret: Int = 0,
  dismissedTokenStart: Option[Int] = None,
  badgePopup: Option[BadgePopup] = None,
  highlighted: Int = 0,
  description: String = "",
  templates: Seq[FindTaskTemplateResp] = Seq.empty,
  templateId: Option[UUID] = None,
  appliedTemplateBody: Option[String] = None,
  projects: Seq[OrganizationProjectResp] = Seq.empty,
  statuses: Seq[FindTaskStatusResp] = Seq.empty,
  labels: Seq[FindTaskLabelResp] = Seq.empty,
  members: Seq[SearchAccountDto] = Seq.empty,
  milestones: Seq[FindMilestoneResp] = Seq.empty,
  steps: Seq[FindMilestoneStepResp] = Seq.empty,
  milestoneStepId: Option[UUID] = None,
  assigneeId: Option[UUID] = None,
  projectId: Option[UUID] = None,
  statusId: Option[UUID] = None,
  priority: Option[TaskPriority] = None,
  labelIds: Set[UUID] = Set.empty,
  startDate: Option[LocalDate] = None,
  dueDate: Option[LocalDate] = None
) {

  /** The milestone of the chosen step. */
  lazy val milestoneId: Option[UUID] =
    milestoneStepId.flatMap(id => steps.find(_.id == id)).map(_.milestoneId)

  lazy val parsed: ParsedQuickInput = TaskQuickInputParser.parse(rawInput)

  lazy val sortedStatuses: Seq[FindTaskStatusResp] = TaskStatusesState(statuses).taskStatusesSorted

  def effectiveStatusId: Option[UUID] = statusId.orElse(sortedStatuses.headOption.map(_.id))

  def withTemplate(template: FindTaskTemplateResp): QuickState =
    copy(description = template.body, appliedTemplateBody = Some(template.body), templateId = Some(template.id))

  def withTemplateChoice(choice: Option[FindTaskTemplateResp]): QuickState =
    copy(
      description = TaskTemplateSelection.descriptionFor(choice),
      appliedTemplateBody = choice.map(_.body),
      templateId = choice.map(_.id)
    )

  /** Seeds the description from the template of the label selected last, while the description is untouched. */
  def withTemplateForLabels(labelsBefore: Set[UUID]): QuickState =
    TaskTemplateSelection
      .onLabelsChanged(templates, labelsBefore, labelIds, description, appliedTemplateBody)
      .fold(this)(withTemplate)
  def effectiveAssigneeId: Option[UUID] = assigneeId.orElse(currentAccountId)
  def effectivePriority: TaskPriority = priority.getOrElse(TaskPriority.Medium)

  /** The selected project's configured work days, or a Mon-Fri fallback when no project is selected yet (this module
    * has no access to the backend-only `Project.DefaultWorkDays` constant).
    */
  def effectiveWorkDays: Set[DayOfWeek] =
    projectId
      .flatMap(id => projects.find(_.id == id))
      .map(_.workDays.map(DayOfWeek.of))
      .getOrElse(QuickState.DefaultWorkDays)

  /** Today, or the next work day when today isn't one, since the backend rejects non-work-day dates. */
  def effectiveStartDate: LocalDate = startDate.getOrElse(WorkDayCalendar.firstWorkDayFrom(today, effectiveWorkDays))

  /** Work days from the start date to the due date, counting both ends. */
  def workDays: Int = WorkDayCalendar.countWorkDays(effectiveStartDate, effectiveDueDate, effectiveWorkDays)

  /** One week after the start date unless picked; a pick that falls before a later-chosen start date is dropped for the
    * same default, rather than left to fail validation.
    */
  def effectiveDueDate: LocalDate =
    dueDate.filterNot(_.isBefore(effectiveStartDate)).getOrElse(effectiveStartDate.plusWeeks(1))

  def withoutToken(token: QuickToken): QuickState =
    copy(
      rawInput = rawInput.patch(token.start, "", token.end - token.start),
      caret = token.start,
      dismissedTokenStart = None,
      highlighted = 0
    )

  def activeToken: Option[QuickToken] =
    TaskQuickInputParser.activeTokenAt(rawInput, caret).filterNot(token => dismissedTokenStart.contains(token.start))

  /** The date picker a typed `@s`/`@d` or a clicked date badge is asking for, with whether a typed token asked. */
  def datePicker: Option[(DatePickerRequest, Boolean)] = {
    val typed = activeToken.map(_.dropdown).filter(QuickDropdown.dateDropdowns.contains).map(_ -> true)
    typed.orElse(badgePopup.map(_.dropdown).filter(QuickDropdown.dateDropdowns.contains).map(_ -> false)).map {
      case (StartDateDropdown, viaToken) =>
        (DatePickerRequest(StartDateDropdown, effectiveStartDate, minDate = None), viaToken)
      case (dropdown, viaToken) =>
        (DatePickerRequest(dropdown, effectiveDueDate, minDate = Some(effectiveStartDate)), viaToken)
    }
  }
}

object QuickState {
  val DefaultWorkDays: Set[DayOfWeek] = WorkDayCalendar.DefaultWorkDays
}

case class QuickPopup(token: QuickToken, options: Seq[QuickOption], highlighted: Int, left: Option[Double] = None)

class CreateTaskQuick(
  taskService: TaskFeService,
  taskStatusFeService: TaskStatusFeService,
  taskLabelFeService: TaskLabelFeService,
  taskTemplateFeService: TaskTemplateFeService,
  projectService: ProjectService,
  milestoneFeService: MilestoneFeService,
  milestoneStepFeService: MilestoneStepFeService,
  organizationServiceFe: OrganizationServiceFe,
  spinnerService: SpinnerService,
  tgClock: TgClock,
  accountService: AccountService,
  currentProjectId: Option[UUID],
  router: TgRouter[FrontendPage],
  modalFactory: ModalFactory,
  localStorage: LocalStorage,
  val toast: Toast,
  onClose: () => Unit
)(implicit ioRuntime: IORuntime)
    extends ToastMessages {

  /** The description typed so far, one per account (the project is part of the form), kept when the modal closes. */
  private val draftStore = accountService.get.map(account =>
    new TaskDescriptionDraftStore(localStorage, account.id, TaskDescriptionDraftStore.QuickScope, None)
  )

  /** A restored text is not the applied template body, so a label's template never replaces it. */
  private val state = Var(
    QuickState(
      today = tgClock.currentDate(),
      currentAccountId = accountService.get.map(_.id),
      projectId = currentProjectId,
      description = draftStore.flatMap(_.load()).getOrElse("")
    )
  )

  /** Off once the task is created, so a save still waiting can't bring the draft back. */
  private val persisting = Var(true)

  private def saveDraft(): Unit =
    if (persisting.now()) draftStore.foreach(_.save(state.now().description))

  private val projectDataLoader = new TaskProjectDataLoader(
    taskStatusFeService,
    taskLabelFeService,
    projectService,
    milestoneFeService,
    milestoneStepFeService,
    organizationServiceFe,
    accountService
  )

  private val tgDateFormater = new TgDateFormater
  private val dateRangeValidation = new DateRangeValidation

  private def projectLabel(project: OrganizationProjectResp): String = s"${project.icon} ${project.name}".trim

  private def matches(query: String, texts: String*): Boolean =
    texts.exists(_.toLowerCase.contains(query.toLowerCase))

  private def optionsFor(current: QuickState, token: QuickToken): Seq[QuickOption] =
    token.dropdown match {
      case StartDateDropdown | DueDateDropdown => Seq.empty
      case MilestoneDropdown =>
        current.milestones
          .sortBy(milestone => (milestone.dueDate.toEpochDay, milestone.name))
          .filter(milestone => matches(token.query, milestone.name))
          .map(milestone =>
            QuickOption(
              milestone.id.toString,
              milestone.name,
              milestone.status.statusName,
              current.milestoneId.contains(milestone.id)
            )
          )
      case MilestoneStepDropdown =>
        current.milestoneId.toSeq
          .flatMap(MilestoneStepLabels.stepsOf(_, current.steps))
          .filter(step => matches(token.query, step.name))
          .map(step =>
            QuickOption(step.id.toString, step.name, step.status.statusName, current.milestoneStepId.contains(step.id))
          )
      case ProjectDropdown =>
        current.projects
          .filter(project => matches(token.query, project.name))
          .sortBy(_.name)
          .map(project =>
            QuickOption(
              project.id.toString,
              projectLabel(project),
              project.description,
              current.projectId.contains(project.id)
            )
          )
      case LabelsDropdown =>
        current.labels
          .filter(label => matches(token.query, label.name))
          .sortBy(_.name)
          .map(label =>
            QuickOption(label.id.toString, label.badgeText, label.description, current.labelIds.contains(label.id))
          )
      case PriorityDropdown =>
        TaskPriority.values
          .filter(priority => matches(token.query, priority.priorityName, priority.shortCode))
          .map(priority =>
            QuickOption(
              priority.value.toString,
              s"${priority.shortCode.toUpperCase} - ${priority.priorityName}",
              priority.description,
              current.effectivePriority == priority,
              Some(priority.badgeColor)
            )
          )
      case AssignedToDropdown =>
        current.members
          .filter(member => matches(token.query, member.fullName, member.email))
          .sortBy(_.fullName)
          .map(member =>
            QuickOption(
              member.id.toString,
              member.fullName,
              member.email,
              current.effectiveAssigneeId.contains(member.id)
            )
          )
      case TaskStatusDropdown =>
        current.sortedStatuses
          .filter(status => matches(token.query, status.name))
          .map(status =>
            QuickOption(
              status.id.toString,
              status.badgeText,
              status.description,
              current.effectiveStatusId.contains(status.id),
              Some(status.badgeColor)
            )
          )
    }

  private def popupAt(current: QuickState, token: QuickToken, left: Option[Double]): QuickPopup = {
    val options = optionsFor(current, token)
    QuickPopup(token, options, current.highlighted.min((options.size - 1).max(0)), left)
  }

  /** A token being typed wins over a popup opened from a badge. A badge popup has no token text to filter or remove,
    * hence the token with an empty query and a negative start.
    */
  private def popupFor(current: QuickState): Option[QuickPopup] =
    current.activeToken
      .filterNot(token => QuickDropdown.dateDropdowns.contains(token.dropdown))
      .map(token => popupAt(current, token, left = None))
      .orElse(
        current.badgePopup.filterNot(popup => QuickDropdown.dateDropdowns.contains(popup.dropdown)).map { badgePopup =>
          popupAt(current, QuickToken(badgePopup.dropdown, "", -1, -1), Some(badgePopup.left))
        }
      )

  private def isBadgeToken(token: QuickToken): Boolean = token.start < 0

  private def toggleBadgePopup(dropdown: QuickDropdown, left: Double): Unit = {
    state.update(current =>
      current.copy(
        badgePopup = Option.when(!current.badgePopup.exists(_.dropdown == dropdown))(BadgePopup(dropdown, left)),
        highlighted = 0
      )
    )
    // a date picker takes focus for its own input as it mounts; pulling it back here would close it again
    if (!QuickDropdown.dateDropdowns.contains(dropdown) || state.now().badgePopup.isEmpty) nameInput.ref.focus()
  }

  private def pickDate(dropdown: QuickDropdown, day: LocalDate): Unit =
    state.update { current =>
      val withoutToken =
        current.activeToken
          .filter(token => QuickDropdown.dateDropdowns.contains(token.dropdown))
          .fold(current)(current.withoutToken)
      val cleared = withoutToken.copy(badgePopup = None)
      if (dropdown == StartDateDropdown) cleared.copy(startDate = Some(day)) else cleared.copy(dueDate = Some(day))
    }

  /** Cancel, Escape, outside click, and (after `pickDate`) OK all end up here. A typed token that is still in the input
    * is dismissed, otherwise the picker would reopen at once.
    */
  private def closeDatePicker(): Unit = {
    state.update { current =>
      current.activeToken
        .filter(token => QuickDropdown.dateDropdowns.contains(token.dropdown))
        .fold(current.copy(badgePopup = None))(token => current.copy(dismissedTokenStart = Some(token.start)))
    }
    nameInput.ref.focus()
  }

  private def choose(token: QuickToken, option: QuickOption): Unit =
    state.update { current =>
      val cleared =
        if (!isBadgeToken(token)) current.withoutToken(token)
        else if (token.dropdown == LabelsDropdown) current
        else current.copy(badgePopup = None, highlighted = 0)
      token.dropdown match {
        case ProjectDropdown    => cleared.copy(projectId = Some(UUID.fromString(option.id)))
        case PriorityDropdown   => cleared.copy(priority = Some(TaskPriority.withValue(option.id.toInt)))
        case TaskStatusDropdown => cleared.copy(statusId = Some(UUID.fromString(option.id)))
        case AssignedToDropdown => cleared.copy(assigneeId = Some(UUID.fromString(option.id)))
        case StartDateDropdown | DueDateDropdown => cleared
        case MilestoneDropdown =>
          val chosen = UUID.fromString(option.id)
          if (cleared.milestoneId.contains(chosen)) cleared
          else cleared.copy(milestoneStepId = MilestoneStepLabels.defaultStepOf(chosen, cleared.steps).map(_.id))
        case MilestoneStepDropdown => cleared.copy(milestoneStepId = Some(UUID.fromString(option.id)))
        case LabelsDropdown =>
          val id = UUID.fromString(option.id)
          cleared
            .copy(labelIds = if (cleared.labelIds.contains(id)) cleared.labelIds - id else cleared.labelIds + id)
            .withTemplateForLabels(cleared.labelIds)
      }
    }

  private def loadProjects(): Unit =
    projectDataLoader.loadProjects().map(projects => state.update(_.copy(projects = projects))).unsafeRunAndForget()

  private def loadProjectData(projectId: Option[UUID]): Unit = {
    state.update(
      _.copy(
        statuses = Seq.empty,
        labels = Seq.empty,
        members = Seq.empty,
        milestones = Seq.empty,
        steps = Seq.empty,
        statusId = None,
        labelIds = Set.empty,
        milestoneStepId = None,
        templates = Seq.empty,
        templateId = None,
        appliedTemplateBody = None
      )
    )
    projectId.foreach { id =>
      taskTemplateFeService
        .findAllByProjectId(id)
        .map { response =>
          if (state.now().projectId.contains(id))
            state.update(_.copy(templates = response.toOption.flatMap(_.body).getOrElse(Seq.empty)))
        }
        .unsafeRunAndForget()
      projectDataLoader
        .loadProjectData(id)
        .map { data =>
          if (state.now().projectId.contains(id)) {
            state.update(
              _.copy(
                statuses = data.statuses,
                labels = data.labels,
                members = data.members,
                milestones = data.milestones,
                steps = data.steps
              )
            )
          }
        }
        .unsafeRunAndForget()
    }
  }

  private def clearDraft(): Unit = {
    persisting.set(false)
    draftStore.foreach(_.clear())
  }

  private def askToOpen(projectId: UUID, taskId: UUID): Unit =
    modalFactory.plainModal(
      message = PlainTextModalMessage("Do you want to open the newly created task?"),
      title = "Task created",
      confirmButtonMsg = "Open task",
      cancelButtonMsg = "Stay here"
    ) { close =>
      close()
      router.route(EditTaskPage(projectId, taskId))
    }

  private def submit(): Unit = {
    val current = state.now()
    val name = current.parsed.taskName
    (current.projectId, current.effectiveStatusId) match {
      case _ if name.isEmpty => toast.error("Enter a task name")
      case (None, _)         => toast.error("Pick a project with ~")
      case (_, None)         => toast.error("The project has no task statuses")
      case (Some(projectId), Some(statusId)) =>
        val now = tgClock.currentInstant
        val dto = CreateTaskAndLinksReq(
          task = CreateTaskReq(
            projectId = projectId,
            name = name,
            description = current.description,
            assignedTo = current.effectiveAssigneeId,
            createdBy = accountService.get.get.id,
            taskStatusId = statusId,
            createdAt = now,
            updatedAt = now,
            priority = current.effectivePriority,
            milestoneStepId = current.milestoneStepId,
            startDate = current.effectiveStartDate,
            dueDate = current.effectiveDueDate,
            taskLabelIds = current.labelIds.toSeq
          ),
          links = Seq.empty
        )
        spinnerService
          .runWithSpinner(taskService.createTask(dto))
          .flatMap(
            _.fold(
              error => IO(toast.error(error)),
              created =>
                IO(toast.success("Task created successfully")) >> IO(clearDraft()) >> IO(onClose()) >>
                  IO(askToOpen(projectId, created.body.get.task.id))
            )
          )
          .unsafeRunAndForget()
    }
  }

  private def caretOf(event: dom.Event): Int =
    event.target.asInstanceOf[dom.html.Input].selectionStart

  private def updateCaret(event: dom.Event): Unit = {
    val caret = caretOf(event)
    state.update(current => if (current.caret == caret) current else current.copy(caret = caret, highlighted = 0))
  }

  private def focusDescription(): Unit =
    Option(descriptionEditor.htmlElement.ref.querySelector("textarea")).foreach {
      case textarea: dom.html.TextArea => textarea.focus()
      case _                           => ()
    }

  private def onInputKeyDown(event: dom.KeyboardEvent): Unit =
    (popupFor(state.now()), event.key) match {
      case (Some(_), "Escape") =>
        event.stopPropagation()
        state.update(current =>
          if (current.activeToken.isDefined) current.copy(dismissedTokenStart = current.activeToken.map(_.start))
          else current.copy(badgePopup = None)
        )
      case (Some(QuickPopup(_, options, _, _)), "ArrowDown" | "ArrowUp") if options.nonEmpty =>
        event.preventDefault()
        val step = if (event.key == "ArrowDown") 1 else -1
        state.update(current =>
          current.copy(highlighted = (popupFor(current).get.highlighted + step + options.size) % options.size)
        )
      case (Some(QuickPopup(token, options, highlighted, _)), "Enter" | "Tab") if options.nonEmpty =>
        event.preventDefault()
        choose(token, options(highlighted))
      case (_, "Tab") if !event.shiftKey =>
        event.preventDefault()
        focusDescription()
      case _ => ()
    }

  private def isDescriptionTextArea(target: dom.EventTarget): Boolean =
    target.isInstanceOf[dom.html.TextArea] && descriptionEditor.htmlElement.ref.contains(target.asInstanceOf[dom.Node])

  private def onWrapperKeyDown(event: dom.KeyboardEvent): Unit =
    if (event.key == "Tab" && event.shiftKey && isDescriptionTextArea(event.target)) {
      event.preventDefault()
      nameInput.ref.focus()
    } else if (event.key == "Enter" && (event.ctrlKey || event.metaKey)) {
      event.preventDefault()
      submit()
    }

  private val uncoloredBadgeCls =
    "inline-flex items-center gap-1 px-2 py-0.5 text-xs font-medium rounded-base bg-neutral-tertiary text-heading"

  private def badge(
    dropdown: QuickDropdown,
    text: String,
    onClear: Option[() => Unit],
    color: Option[TgBadgeColor] = None,
    isOpen: Boolean = false
  ): HtmlElement =
    span(
      cls(
        color.fold(uncoloredBadgeCls)(
          TgBadgeStyles.container(_, TgBadgeSize.Default, bordered = true, pill = false, action = None, "gap-1")
        )
      ),
      cls("cursor-pointer"),
      cls(if (isOpen) "ring-2 ring-blue-400" else ""),
      // keeps the name input focused, so its blur does not close the popup this click is about to toggle
      onMouseDown.preventDefault --> Observer.empty,
      // stopPropagation: a date picker opened by this click starts listening for outside clicks as it mounts, and
      // would otherwise treat the very click that opened it as one
      onClick.stopPropagation --> (event =>
        toggleBadgePopup(dropdown, event.currentTarget.asInstanceOf[dom.html.Element].offsetLeft)
      ),
      text,
      onClear.map(clear =>
        button(
          `type`("button"),
          cls("text-body hover:text-heading cursor-pointer"),
          aria.label(s"Remove $text"),
          TgIcons.closeIcon("w-3 h-3"),
          onClick.stopPropagation.mapToUnit --> (_ => clear())
        )
      )
    )

  private def primaryBadges: Signal[Seq[HtmlElement]] =
    state.signal.map { current =>
      val project =
        current.projects.find(p => current.projectId.contains(p.id)).fold("No project")(projectLabel)
      val priorityClear = current.priority.map(_ => () => state.update(_.copy(priority = None)))
      val statusDto = current.sortedStatuses.find(s => current.effectiveStatusId.contains(s.id))
      val assigneeClear = current.assigneeId.map(_ => () => state.update(_.copy(assigneeId = None)))
      val assignee = current.members.find(member => current.effectiveAssigneeId.contains(member.id))
      Seq(
        Some(badge(ProjectDropdown, project, current.projectId.map(_ => () => state.update(_.copy(projectId = None))))),
        Some(
          badge(
            MilestoneDropdown,
            current.milestones
              .find(milestone => current.milestoneId.contains(milestone.id))
              .fold("No milestone")(_.name),
            current.milestoneStepId.map(_ => () => state.update(_.copy(milestoneStepId = None)))
          )
        ),
        Some(
          badge(
            MilestoneStepDropdown,
            current.steps.find(step => current.milestoneStepId.contains(step.id)).fold("No step")(_.name),
            None
          )
        ),
        Some(
          badge(
            PriorityDropdown,
            current.effectivePriority.shortCode,
            priorityClear,
            Some(current.effectivePriority.badgeColor)
          )
        ),
        statusDto.map(dto =>
          badge(
            TaskStatusDropdown,
            dto.badgeText,
            current.statusId.map(_ => () => state.update(_.copy(statusId = None))),
            Some(dto.badgeColor)
          )
        ),
        assignee.map(member => badge(AssignedToDropdown, member.fullName, assigneeClear))
      ).flatten
    }

  private def labelRowBadges: Signal[Seq[HtmlElement]] = state.signal.map(labelBadges)

  private def dateBadges: Signal[Seq[HtmlElement]] =
    state.signal.map { current =>
      Seq(
        dateBadge(
          StartDateDropdown,
          DateEmoji.Start,
          current.effectiveStartDate,
          current.startDate.map(_ => () => state.update(_.copy(startDate = None))),
          current
        ),
        dateBadge(
          DueDateDropdown,
          DateEmoji.Due,
          current.effectiveDueDate,
          current.dueDate.map(_ => () => state.update(_.copy(dueDate = None))),
          current
        ),
        durationBadge(current),
        daysLeftBadge(current)
      )
    }

  private def durationBadge(current: QuickState): HtmlElement = {
    val spec =
      TeamDailyTaskBadges.duration(current.effectiveStartDate, current.effectiveDueDate, current.effectiveWorkDays)
    TgBadge(text = spec.text, color = spec.color, bordered = true).element
  }

  private def daysLeftBadge(current: QuickState): HtmlElement = {
    val spec =
      TeamDailyTaskBadges.daysLeft(current.effectiveDueDate, current.today, current.effectiveWorkDays)
    TgBadge(text = spec.text, color = spec.color, bordered = true).element
  }

  private def dateBadge(
    dropdown: QuickDropdown,
    prefix: String,
    date: LocalDate,
    onClear: Option[() => Unit],
    current: QuickState
  ): HtmlElement =
    badge(
      dropdown,
      s"$prefix ${tgDateFormater.asAmericanDateWithDayAbrv(date)}",
      onClear,
      Some(TgBadgeColor.Gray),
      isOpen = current.datePicker.exists(_._1.dropdown == dropdown)
    )

  private def labelBadges(current: QuickState): Seq[HtmlElement] = {
    val selected = current.labels.filter(label => current.labelIds.contains(label.id))
    if (selected.isEmpty) Seq(badge(LabelsDropdown, "+ Labels", None))
    else
      selected.map { label =>
        badge(
          LabelsDropdown,
          label.badgeText,
          Some(() => state.update(current => current.copy(labelIds = current.labelIds - label.id))),
          Some(label.badgeColor)
        )
      }
  }

  private def popupElement(popup: QuickPopup): HtmlElement =
    QuickOptionsPopup(
      options = popup.options,
      isHighlighted = index => state.signal.map(popupFor).map(_.exists(_.highlighted == index)).distinct,
      onChoose = option => choose(popup.token, option),
      widthCls = popup.left.fold("w-full")(_ => "w-72 max-w-full"),
      leftPx = popup.left
    ).element

  /** Rebuilt only when the token or options change, not on every highlight move, so the list keeps its scroll. */
  private def popupSlot(belongsHere: QuickPopup => Boolean): Signal[Option[HtmlElement]] =
    state.signal
      .map(popupFor)
      .map(_.filter(belongsHere).map(_.copy(highlighted = 0)))
      .distinct
      .map(_.map(popupElement))

  private def datePicker(request: DatePickerRequest): HtmlElement =
    div(
      cls("quick-date-picker"),
      CalendarPickerPopup(
        initialMonth = request.selected,
        today = state.now().today,
        tgDateFormater = tgDateFormater,
        selected = Some(request.selected),
        minDate = request.minDate,
        isDisabled = day => dateRangeValidation.isWeekend(day, state.now().effectiveWorkDays),
        onPick = day => pickDate(request.dropdown, day),
        onClose = () => closeDatePicker()
      ).element
    )

  /** The picker for a typed `@s`/`@d` goes under the name input, the one for a clicked badge under the badge row. */
  private def datePickerSlot(viaToken: Boolean): Signal[Option[HtmlElement]] =
    state.signal
      .map(_.datePicker.collect { case (request, typed) if typed == viaToken => request })
      .distinct
      .map(_.map(datePicker))

  private def isInsideDatePicker(target: dom.EventTarget): Boolean =
    target match {
      case element: dom.Element => element.closest(".quick-date-picker") != null
      case _                    => false
    }

  /** One row of badges. It is its own positioned box, so the popup of a clicked badge opens right under that row, and
    * `offsetLeft` of a badge is measured from the same box the popup is positioned in.
    */
  private def badgeRow(
    badges: Signal[Seq[HtmlElement]],
    dropdowns: Set[QuickDropdown],
    extra: Modifier[HtmlElement]*
  ): HtmlElement =
    div(
      cls("relative"),
      div(cls("flex flex-wrap gap-1.5"), children <-- badges),
      child.maybe <-- popupSlot(popup => popup.left.isDefined && dropdowns.contains(popup.token.dropdown)),
      extra
    )

  private val nameInput =
    input(
      `type`("text"),
      cls(tgInputStyle),
      placeholder("Task name"),
      autoFocus(true),
      controlled(
        value <-- state.signal.map(_.rawInput),
        onInput.mapToValue --> (raw =>
          state.update(_.copy(rawInput = raw, dismissedTokenStart = None, badgePopup = None, highlighted = 0))
        )
      ),
      onInput --> (event => updateCaret(event)),
      onKeyUp --> (event => updateCaret(event)),
      onClick --> (event => updateCaret(event)),
      onKeyDown --> (event => onInputKeyDown(event)),
      // focus moving into a date picker is the picker opening, not the name input being left
      onBlur.filterNot(event => isInsideDatePicker(event.relatedTarget)).mapToUnit --> (_ =>
        state.update(current => current.copy(dismissedTokenStart = current.activeToken.map(_.start), badgePopup = None))
      ),
      state.signal.map(_.caret).distinct.changes --> (caret =>
        Option(dom.document.activeElement).collect { case el: dom.html.Input => el }.foreach { el =>
          if (el.selectionStart != caret) el.setSelectionRange(caret, caret)
        }
      )
    )

  private val descriptionEditor = state.wysiwygSplitEditorSig(
    inputAndUpdater = selectorAndUpdaterMacro(_.description),
    labelValue = "Description",
    placeholderValue = "Describe the task",
    minHeightRem = 20,
    minWidthRem = 30
  )

  val element: HtmlElement =
    div(
      cls(
        "fixed inset-0 z-[100] flex items-start justify-center overflow-y-auto pt-4 pb-8 px-4 bg-white/90 dark:bg-neutral-primary/90"
      ),
      onKeyDown --> (event => onWrapperKeyDown(event)),
      state.signal.map(_.description).distinct.changes --> Observer[String](_ => saveDraft()),
      onUnmountCallback { _ =>
        descriptionEditor.flush()
        saveDraft()
      },
      onClick.filter(event => event.target == event.currentTarget).mapToUnit --> (_ => onClose()),
      onMountCallback { _ =>
        loadProjects()
        nameInput.ref.focus()
      },
      // on the document, not the wrapper, so Escape closes even when focus has dropped to the page body; a popup
      // handling its own Escape stops the event before it gets here
      documentEvents(_.onKeyDown).filter(_.key == "Escape").mapToUnit --> (_ => onClose()),
      state.signal.map(_.projectId).distinct --> (projectId => loadProjectData(projectId)),
      div(
        cls(ModalStyles.contentBoxCls),
        cls("w-full max-w-[80rem]"),
        div(
          cls(ModalStyles.headerCls),
          h3(cls(ModalStyles.titleCls), "Quick task"),
          button(
            `type`("button"),
            cls(ModalStyles.closeButtonCls),
            aria.label("Close"),
            TgIcons.closeIcon("w-4 h-4"),
            onClick.mapToUnit --> (_ => onClose())
          )
        ),
        div(
          cls("relative mb-3"),
          nameInput,
          child.maybe <-- popupSlot(_.left.isEmpty),
          child.maybe <-- datePickerSlot(viaToken = true),
          p(
            cls("mt-1.5 text-xs text-body-subtle"),
            "~project  #label  !priority  $status  %assignee  -milestone  +step  @s start  @d due"
          )
        ),
        div(
          cls("flex flex-col gap-1.5 mb-4"),
          badgeRow(labelRowBadges, Set(LabelsDropdown)),
          badgeRow(
            primaryBadges,
            Set(
              ProjectDropdown,
              MilestoneDropdown,
              MilestoneStepDropdown,
              PriorityDropdown,
              TaskStatusDropdown,
              AssignedToDropdown
            )
          ),
          badgeRow(dateBadges, Set.empty, child.maybe <-- datePickerSlot(viaToken = false))
        ),
        div(
          cls("mb-4"),
          child <-- TaskTemplatePicker(
            state.signal.map(_.templates).distinct,
            state.signal.map(_.templateId).distinct,
            Observer[Option[FindTaskTemplateResp]](choice => state.update(_.withTemplateChoice(choice)))
          )
        ),
        descriptionEditor.htmlElement.amend(cls("mb-4")),
        div(
          cls("flex justify-end gap-2"),
          button(
            `type`("button"),
            cls(
              "text-body bg-neutral-secondary-medium border border-default-medium hover:bg-neutral-tertiary-medium font-medium rounded-base text-xs px-3 py-1.5 cursor-pointer"
            ),
            "Cancel",
            onClick.mapToUnit --> (_ => onClose())
          ),
          button(
            `type`("button"),
            cls(TgHtmlButton.tailwindSmallButton),
            "Create",
            onClick.mapToUnit --> (_ => submit())
          )
        )
      )
    )
}
