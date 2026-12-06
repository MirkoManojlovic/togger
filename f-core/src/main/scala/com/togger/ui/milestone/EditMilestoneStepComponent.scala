package com.togger.ui.milestone

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import com.raquo.laminar.api.L._
import com.togger.common.TgClock
import com.togger.components.button.TgHtmlButton
import com.togger.dto.FindMilestoneStepResp
import com.togger.dto.MilestoneStepVersionDto
import com.togger.dto.UpdateMilestoneStepReq
import com.togger.markdown.TgMarkdown
import com.togger.milestone.MilestoneStepStatus
import com.togger.routes.FrontendPage
import com.togger.routes.Pages.ShowMilestoneStepsPage
import com.togger.routes.TgRouter
import com.togger.toast.ToastMessages
import com.togger.ui.auth.TgCard
import com.togger.ui.auth.TgInput.TgInputSyntax
import com.togger.ui.auth.TgInput.tgInputStyle
import com.togger.ui.auth.TgInputType
import com.togger.ui.components.CalendarPickerPopup
import com.togger.ui.components.ChartColorBadgeColor
import com.togger.ui.components.QuickOption
import com.togger.ui.components.QuickOptionsPopup
import com.togger.ui.components.TgBadge
import com.togger.ui.components.TgBadgeColor
import com.togger.ui.components.wysiwyg.WYSIWYGTextEditorSplit
import com.togger.ui.components.wysiwyg.WYSIWYGTextEditorSplit.WYSIWYGTextEditorSplitSyntax
import com.togger.ui.modal.ModalStyles
import com.togger.ui.project.ProjectService
import com.togger.ui.spinner.SpinnerService
import com.togger.ui.task.DateEmoji
import com.togger.ui.task.TgDateFormater
import com.togger.ui.toast.Toast
import com.togger.util.FrontendMacros.selectorAndUpdaterMacro
import org.scalajs.dom

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID

case class EditMilestoneStepForm(
  id: UUID = UUID.randomUUID(),
  name: String = "",
  description: String = "",
  status: String = MilestoneStepStatus.Planned.value.toString,
  startDate: String = "",
  dueDate: String = "",
  endDate: String = "",
  changeComment: String = ""
) {
  def stepStatus: MilestoneStepStatus = MilestoneStepStatus.withValue(status.toInt)
}

/** Edits a step; every save is a new version and needs a change comment. Done and Abandoned are chosen in a dialog. */
class EditMilestoneStepComponent(
  milestoneStepService: MilestoneStepFeService,
  milestoneService: MilestoneFeService,
  projectService: ProjectService,
  router: TgRouter[FrontendPage],
  spinnerService: SpinnerService,
  tgMarkdown: TgMarkdown,
  tgDateFormater: TgDateFormater,
  tgClock: TgClock,
  projectId: UUID,
  milestoneStepId: UUID,
  val toast: Toast
)(implicit ioRuntime: IORuntime)
    extends ToastMessages {

  val formState = Var(EditMilestoneStepForm(id = milestoneStepId))

  private val milestoneIdVar = Var(Option.empty[UUID])
  private val milestoneRangeVar = Var("" -> "")
  private val workDaysVar = Var(Set.empty[DayOfWeek])
  private val versionsVar = Var(Seq.empty[MilestoneStepVersionDto])

  private def applyStep(step: FindMilestoneStepResp): Unit =
    formState.set(
      EditMilestoneStepForm(
        id = step.id,
        name = step.name,
        description = step.description,
        status = step.status.value.toString,
        startDate = step.startDate.toString,
        dueDate = step.dueDate.toString,
        endDate = step.endDate.map(_.toString).getOrElse("")
      )
    )

  private def loadVersions(): IO[Unit] =
    milestoneStepService.listAllVersions(milestoneStepId).map {
      case Left(failure)  => toast.error(failure)
      case Right(success) => versionsVar.set(success.body.getOrElse(Seq.empty).sortBy(_.createdAt).reverse)
    }

  private def load(): IO[Unit] =
    milestoneStepService.findMilestoneStepById(milestoneStepId).flatMap {
      case Left(failure) => IO(toast.error(failure))
      case Right(success) =>
        val step = success.body.get
        applyStep(step)
        milestoneIdVar.set(Some(step.milestoneId))
        for {
          milestoneResult <- milestoneService.findMilestoneById(step.milestoneId)
          projectResult <- projectService.findById(projectId)
          _ <- loadVersions()
        } yield {
          milestoneResult
            .foreach(m => milestoneRangeVar.set(m.body.get.startDate.toString -> m.body.get.dueDate.toString))
          projectResult.foreach(p => workDaysVar.set(p.body.get.workDays.map(DayOfWeek.of)))
        }
    }

  spinnerService.runWithSpinner(load()).unsafeRunAndForget()

  /** Why the form cannot be saved; nothing when it can. */
  private def errorsOf(form: EditMilestoneStepForm, range: (String, String), workDays: Set[DayOfWeek]): List[String] = {
    val draft = MilestoneStepDraft(form.name, form.description, form.startDate, form.dueDate)
    val endDate = MilestoneStepsDraft.parseDate(form.endDate)
    val endErrors =
      if (form.stepStatus.isClosing)
        MilestoneStepClose.endDateErrors(
          endDate,
          MilestoneStepsDraft.parseDate(form.startDate).getOrElse(LocalDate.MIN),
          workDays
        )
      else Nil
    MilestoneStepsDraft.errors(draft, range._1, range._2, workDays) ++ endErrors ++
      MilestoneStepClose.commentErrors(form.changeComment)
  }

  private val errors: Signal[List[String]] =
    formState.signal.combineWith(milestoneRangeVar.signal, workDaysVar.signal).map { case (form, range, workDays) =>
      errorsOf(form, range, workDays)
    }

  private def save(form: EditMilestoneStepForm, successMessage: String, afterSave: => Unit): Unit =
    (MilestoneStepsDraft.parseDate(form.startDate), MilestoneStepsDraft.parseDate(form.dueDate)) match {
      case (Some(start), Some(due)) =>
        val dto = UpdateMilestoneStepReq(
          id = form.id,
          name = form.name.trim,
          description = form.description,
          status = form.stepStatus,
          startDate = start,
          dueDate = due,
          endDate = MilestoneStepsDraft.parseDate(form.endDate),
          changeComment = form.changeComment.trim
        )
        spinnerService
          .runWithSpinner(milestoneStepService.updateMilestoneStep(dto))
          .flatMap(
            _.fold(
              failure => IO(toast.error(failure)),
              success =>
                IO {
                  toast.success(successMessage)
                  applyStep(success.body.get)
                } >> loadVersions() >> IO(afterSave)
            )
          )
          .unsafeRunAndForget()
      case _ => ()
    }

  private val submitter = Observer[EditMilestoneStepForm](save(_, "Milestone step saved as a new version", ()))

  // ---- close

  private val closeDialogOpen = Var(false)
  private val closeStatus = Var[MilestoneStepStatus](MilestoneStepStatus.Done)
  private val closeEndDate = Var(tgClock.currentDate().toString)
  private val closeComment = Var("")

  private def closeErrors: Signal[List[String]] =
    closeEndDate.signal.combineWith(closeComment.signal, formState.signal, workDaysVar.signal).map {
      case (endDate, comment, form, workDays) =>
        MilestoneStepClose.endDateErrors(
          MilestoneStepsDraft.parseDate(endDate),
          MilestoneStepsDraft.parseDate(form.startDate).getOrElse(LocalDate.MIN),
          workDays
        ) ++ MilestoneStepClose.commentErrors(comment)
    }

  private def openCloseDialog(status: MilestoneStepStatus): Unit = {
    closeStatus.set(status)
    closeComment.set("")
    closeEndDate.set(Some(formState.now().endDate).filter(_.nonEmpty).getOrElse(tgClock.currentDate().toString))
    closePickerOpen.set(false)
    closeStatusPopupOpen.set(false)
    closeDialogOpen.set(true)
  }

  private def closeStep(): Unit = {
    val closed = formState
      .now()
      .copy(
        status = closeStatus.now().value.toString,
        endDate = closeEndDate.now(),
        changeComment = closeComment.now()
      )
    closeDialogOpen.set(false)
    save(
      closed,
      "Milestone step closed",
      milestoneIdVar.now().foreach(milestoneId => router.route(ShowMilestoneStepsPage(projectId, milestoneId)))
    )
  }

  private val closePickerOpen = Var(false)

  private def closePicker: HtmlElement = {
    val picked = MilestoneStepsDraft.parseDate(closeEndDate.now()).getOrElse(tgClock.currentDate())
    CalendarPickerPopup(
      initialMonth = picked,
      today = tgClock.currentDate(),
      tgDateFormater = tgDateFormater,
      selected = Some(picked),
      minDate = MilestoneStepsDraft.parseDate(formState.now().startDate),
      isDisabled = day => !workDaysVar.now().contains(day.getDayOfWeek),
      onPick = day => closeEndDate.set(day.toString),
      onClose = () => closePickerOpen.set(false)
    ).element
  }

  private def closeEndDateField: HtmlElement =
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
          MilestoneStepsDraft
            .parseDate(raw)
            .fold(raw)(date => s"${DateEmoji.End} ${tgDateFormater.asAmericanDate(date)}")
        ),
        // stopPropagation keeps this click from reaching the popup's own outside-click listener
        onClick.stopPropagation.mapToUnit --> (_ => closePickerOpen.update(!_))
      ),
      child.maybe <-- closePickerOpen.signal.map(Option.when(_)(closePicker))
    )

  private val closeStatusPopupOpen = Var(false)

  private def closeStatusPopup: HtmlElement =
    QuickOptionsPopup(
      options = MilestoneStepClose.closingStatuses.map(status =>
        QuickOption(
          status.value.toString,
          status.toStringWithEmoji,
          status.description,
          closeStatus.now() == status,
          Some(ChartColorBadgeColor.of(status))
        )
      ),
      onChoose = option => {
        closeStatus.set(MilestoneStepStatus.withValue(option.id.toInt))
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
        child <-- closeStatus.signal.map(status =>
          TgBadge(text = status.toStringWithEmoji, color = ChartColorBadgeColor.of(status), bordered = true).element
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

  /** One per opening of the dialog. It reports without a delay, so that Close step cannot save a comment that lacks
    * what was typed last.
    */
  private def closeCommentEditor: WYSIWYGTextEditorSplit =
    WYSIWYGTextEditorSplit(
      inputSignal = closeComment.signal,
      inputStateUpdater = closeComment.writer,
      labelValue = "Change comment",
      placeholderValue = "Why is the step closed?",
      minHeightRem = 14,
      minWidthRem = 36,
      debounceTimeMillis = 0
    )

  private def closeDialog: HtmlElement =
    div(
      cls(ModalStyles.wrapperCls),
      ModalStyles.closeOnBackdropOrEscape(Observer(_ => closeDialogOpen.set(false))),
      div(
        cls(ModalStyles.contentBoxCls),
        cls("w-full max-w-4xl max-h-full overflow-y-auto"),
        h3(cls(ModalStyles.titleCls), cls("mb-4"), "Close step"),
        div(cls("mb-4"), closeStatusField),
        label(cls("block mb-2.5 text-sm font-medium text-heading"), "End date"),
        closeEndDateField,
        closeCommentEditor.htmlElement.amend(cls("mt-4")),
        children <-- closeErrors.map(_.map(error => p(cls("mt-2 text-sm text-danger"), error))),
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
            "Close step",
            disabled <-- closeErrors.map(_.nonEmpty),
            onClick.mapToUnit --> (_ => closeStep())
          )
        )
      )
    )

  // ---- form

  private val nameInput = formState.tgInputManualErrorLPSig(
    inputAndUpdater = selectorAndUpdaterMacro(_.name),
    errors = EventStream.empty,
    labelValue = "Step name",
    tgInputType = TgInputType.Text
  )

  private val dateBadges = new MilestoneDateBadges(
    dates = formState.signal.map(form => form.startDate -> form.dueDate),
    currentDates = () => formState.now().startDate -> formState.now().dueDate,
    currentWorkDays = () => workDaysVar.now(),
    onDates = (start, due) => formState.update(_.copy(startDate = start.toString, dueDate = due.toString)),
    tgClock = tgClock,
    endDate = formState.signal.map(_.endDate),
    daysLeftWorkDays = Some(workDaysVar.signal)
  )

  private val descriptionEditor = formState.wysiwygSplitEditorSig(
    inputAndUpdater = selectorAndUpdaterMacro(_.description),
    labelValue = "Step description",
    minHeightRem = 10,
    minWidthRem = 0
  )

  private val changeCommentEditor = formState.wysiwygSplitEditorSig(
    inputAndUpdater = selectorAndUpdaterMacro(_.changeComment),
    labelValue = "Change comment",
    placeholderValue = "What changed and why?",
    minHeightRem = 8,
    minWidthRem = 0
  )

  private val statusMenuOpen = Var(false)

  private val statusBadge: HtmlElement =
    div(
      cls("relative"),
      child <-- formState.signal.map(_.status).distinct.map { value =>
        val status = MilestoneStepStatus.withValue(value.toInt)
        TgBadge(text = status.toStringWithEmoji, color = ChartColorBadgeColor.of(status), bordered = true).element
          .amend(
            cls("cursor-pointer"),
            cls("ring-2 ring-blue-500") <-- statusMenuOpen.signal,
            // stopPropagation keeps this click from reaching the menu's own outside-click listener
            onClick.stopPropagation.mapToUnit --> (_ => statusMenuOpen.update(!_))
          )
      },
      child.maybe <-- statusMenuOpen.signal.map(Option.when(_)(statusMenu))
    )

  private def statusMenu: HtmlElement =
    QuickOptionsPopup(
      options = MilestoneStepStatus.values.map(status =>
        QuickOption(
          status.value.toString,
          status.toStringWithEmoji,
          status.description,
          formState.now().status == status.value.toString,
          Some(ChartColorBadgeColor.of(status))
        )
      ),
      onChoose = option => {
        val status = MilestoneStepStatus.withValue(option.id.toInt)
        if (status.isClosing) openCloseDialog(status)
        else formState.update(_.copy(status = option.id, endDate = ""))
        statusMenuOpen.set(false)
      },
      widthCls = "w-64"
    ).element.amend(
      onMountBind { ctx =>
        val rootNode = ctx.thisNode.ref
        documentEvents(_.onClick)
          .filter(event => !rootNode.contains(event.target.asInstanceOf[dom.Node]))
          .mapToUnit --> (_ => statusMenuOpen.set(false))
      },
      onMountBind(_ =>
        documentEvents(_.onKeyDown).filter(_.key == "Escape").mapToUnit --> (_ => statusMenuOpen.set(false))
      )
    )

  private def historyRow(modifiers: Modifier[HtmlElement]*): HtmlElement =
    div(cls("flex flex-wrap items-center gap-1.5"), modifiers)

  private def versionCard(version: MilestoneStepVersionDto): HtmlElement =
    div(
      cls("mb-3 p-3 flex flex-col gap-2 border border-default rounded-base bg-neutral-primary-soft shadow-md"),
      div(
        cls("flex items-start justify-between gap-2"),
        div(cls("min-w-0 text-sm font-medium text-heading break-words"), s"📌 ${version.name}"),
        div(
          cls("shrink-0 text-xs text-body-subtle"),
          s"🕒 Created At ${tgDateFormater.yearMonthDayTimeFormat(version.createdAt)} UTC"
        )
      ),
      historyRow(
        TgBadge(
          text = version.status.toStringWithEmoji,
          color = ChartColorBadgeColor.of(version.status),
          bordered = true
        ).element,
        TgBadge(text = s"🔢 Position ${version.position + 1}", color = TgBadgeColor.Gray).element
      ),
      historyRow(
        TgBadge(text = tgDateFormater.asStartDate(version.startDate), color = TgBadgeColor.Gray).element,
        TgBadge(text = tgDateFormater.asDueDate(version.dueDate), color = TgBadgeColor.Gray).element,
        version.endDate.map(end => TgBadge(text = tgDateFormater.asEndDate(end), color = TgBadgeColor.Success).element)
      ),
      Option.when(version.changeComment.nonEmpty)(
        div(
          cls("pt-2 flex items-start gap-1.5 border-t border-default"),
          span(cls("text-sm"), "💬"),
          div(cls("min-w-0"), tgMarkdown.toLaminarDiv(version.changeComment))
        )
      )
    )

  /** Read-only: every version with its state and the comment that explains it. */
  private def historyPanel: HtmlElement =
    div(
      cls("mt-6"),
      h4(cls("mb-2 text-sm font-medium text-heading"), "🕘 Version history"),
      children <-- versionsVar.signal.map(_.map(versionCard))
    )

  val element: HtmlElement =
    div(
      display.flex,
      flexDirection.column,
      alignItems.center,
      child.maybe <-- closeDialogOpen.signal.map(Option.when(_)(closeDialog)),
      TgCard
        .headerNoFooter(
          header = TgCard.CardHeader.plainText("Edit milestone step", TgCard.CardHeaderSize.H3),
          body = TgCard.HtmlCardContent(
            div(
              form(
                onSubmit.preventDefault.mapTo(formState.now()) --> submitter,
                nameInput.htmlElement.amend(cls("mb-4 max-w-[60ch]")),
                div(
                  cls("mb-4 flex flex-col gap-1.5"),
                  div(cls("flex flex-wrap items-center gap-1.5"), statusBadge),
                  dateBadges.element
                ),
                descriptionEditor.htmlElement.amend(cls("mb-4")),
                changeCommentEditor.htmlElement.amend(cls("mb-4")),
                children <-- errors.map(_.map(error => p(cls("mb-2 text-sm text-red-600 dark:text-red-500"), error))),
                div(
                  cls("flex justify-end gap-2"),
                  button(
                    typ("button"),
                    cls(TgHtmlButton.tailwindExtraSmallButton),
                    "Back to steps",
                    onClick.mapToUnit --> (_ =>
                      milestoneIdVar.now().foreach(id => router.route(ShowMilestoneStepsPage(projectId, id)))
                    )
                  ),
                  TgHtmlButton.updateSmall(errors.map(_.nonEmpty).changes)
                )
              ),
              historyPanel
            )
          )
        )
        .element
        .amend(cls("w-full mb-4"))
    )
}
