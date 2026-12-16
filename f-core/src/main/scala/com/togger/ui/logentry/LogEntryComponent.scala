package com.togger.ui.logentry

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import com.raquo.laminar.api.L._
import com.togger.common.TgClock
import com.togger.components.button.TgHtmlButton
import com.togger.dto.CreateLogEntriesBulkReq
import com.togger.dto.LogEntryDto
import com.togger.logentry.LogEntryDays
import com.togger.logentry.LogEntryStatus
import com.togger.markdown.TgMarkdown
import com.togger.routes.FrontendPage
import com.togger.routes.TgRouter
import com.togger.toast.ToastMessages
import com.togger.ui.auth._
import com.togger.ui.components.DraftOfferNote
import com.togger.ui.components.LogEntryStatusBadgeColor.LogEntryStatusBadgeColorOps
import com.togger.ui.components._
import com.togger.ui.components.wysiwyg.WYSIWYGTextEditorSplit.WYSIWYGTextEditorSplitSyntax
import com.togger.ui.components.wysiwyg.WYSIWYGTriggerEvent
import com.togger.ui.modal.ModalFactory
import com.togger.ui.modal.PlainModalVariant
import com.togger.ui.modal.PlainTextModalMessage
import com.togger.ui.organization.TgIcons
import com.togger.ui.spinner.SpinnerService
import com.togger.ui.task.TaskFeService
import com.togger.ui.task.TgDateFormater
import com.togger.ui.toast.Toast
import com.togger.util.FrontendMacros.selectorAndUpdaterMacro
import org.scalajs.dom

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID
import scala.util.Try

case class LogEntryForm(
  logEntryId: Option[UUID] = None,
  taskId: UUID,
  status: String = "",
  text: String = "",
  date: String = "",
  createdByName: String = ""
) {
  lazy val logDate: LocalDate = LocalDate.parse(date)
}

object LogEntryForm {
  def default(taskId: UUID, tgClock: TgClock) =
    LogEntryForm(
      taskId = taskId,
      status = LogEntryStatus.InProgress.value.toString,
      date = tgClock.currentDate().toString
    )

  def fromDto(dto: LogEntryDto) =
    LogEntryForm(
      logEntryId = Some(dto.id),
      taskId = dto.taskId,
      status = dto.status.value.toString,
      text = dto.text,
      date = dto.logDate.toString,
      createdByName = dto.createdByName
    )
}

/** The date/status badge popup currently open above the editor, if any. `consume` is `Some` when a typed trigger
  * (`@`/`+`) opened it — picking a value then also deletes the trigger text from the editor — and `None` when a click
  * on the badge itself opened it, which has no token to remove.
  */
sealed trait ActivePopup {
  def viaTrigger: Boolean
}

object ActivePopup {
  case class DateOpen(consume: Option[() => Unit]) extends ActivePopup {
    override val viaTrigger: Boolean = consume.isDefined
  }

  case class StatusOpen(query: String, consume: Option[() => Unit]) extends ActivePopup {
    override val viaTrigger: Boolean = consume.isDefined
  }
}

/** @param taskDates
  *   the saved start and end date of the task, read each time the date picker opens so an update of the task shows
  *   there: a log entry can't predate the start date, or come after the end date if the task has one.
  * @param takenDates
  *   the status of every other log entry the task already has, keyed by its date (the caller excludes this entry's own
  *   date, if any) — each such date is disabled in the date picker, to keep one entry per day, and ringed in that
  *   status's badge color so it's visibly distinct from a plain disabled (non-work-day) day.
  * @param workDays
  *   the owning project's configured work days — non-work days are disabled in the date picker, same as a taken date.
  */
class LogEntryComponent(
  logEntryForm: LogEntryForm,
  taskService: TaskFeService,
  spinnerService: SpinnerService,
  accountService: AccountService,
  tgClock: TgClock,
  router: TgRouter[FrontendPage],
  val toast: Toast,
  modalFactory: ModalFactory,
  tgMarkdown: TgMarkdown,
  taskDates: () => (LocalDate, Option[LocalDate]),
  takenDates: Map[LocalDate, LogEntryStatus],
  workDays: Set[DayOfWeek],
  draftStore: Option[LogEntryDraftStore],
  carriedOver: Option[LogEntryDraft]
)(implicit
  IORuntime: IORuntime
) extends ToastMessages {
  private val formState = Var(logEntryForm)
  private val displayAsEditVar = Var(false)
  private val tgDateFormater = new TgDateFormater
  // the days a new entry is written for; the date of `formState` is always the earliest of them
  private val selectedDatesVar = Var(Try(LocalDate.parse(logEntryForm.date)).toOption.toSet)

  private val isNewEntry = logEntryForm.logEntryId.isEmpty
  // what the form holds before anything is changed: the saved entry, or the empty new one
  private val savedDraft = currentDraft()
  // a stored draft that differs from it, waiting for the user to restore or discard it
  private val draftOfferVar = Var(draftStore.flatMap(_.load()).filter(_ != savedDraft))
  // off until an offered draft is answered, and again once the entry is saved, so neither is overwritten
  private val savingDraft = Var(draftOfferVar.now().isEmpty)
  // a saved entry with a draft opens in its form, where the offer is
  if (!isNewEntry && draftOfferVar.now().isDefined) displayAsEditVar.set(true)

  private def currentDraft(): LogEntryDraft = {
    val form = formState.now()
    val dates = if (isNewEntry) selectedDatesVar.now() else Try(LocalDate.parse(form.date)).toOption.toSet
    LogEntryDraft(form.text, form.status, dates.toList.sortBy(_.toEpochDay))
  }

  private def saveDraft(): Unit =
    if (savingDraft.now()) draftStore.foreach(_.save(currentDraft(), savedDraft))

  private def forgetDraft(): Unit = {
    savingDraft.set(false)
    draftStore.foreach(_.clear())
  }

  /** The task's dates or the other entries may have changed since the draft was written. */
  private def restoreDraft(draft: LogEntryDraft): Unit = {
    val (start, end) = taskDates()
    val usable = draft.keeping(
      day => !day.isBefore(start) && !end.exists(day.isAfter) && !takenDates.contains(day),
      savedDraft.dates
    )
    selectedDatesVar.set(usable.dates.toSet)
    formState.update(form =>
      form.copy(text = usable.text, status = usable.status, date = usable.dates.headOption.fold(form.date)(_.toString))
    )
    draftOfferVar.set(None)
    savingDraft.set(true)
    saveDraft()
  }

  private def discardDraft(): Unit = {
    draftStore.foreach(_.clear())
    draftOfferVar.set(None)
    savingDraft.set(true)
  }

  val entryId: Option[UUID] = logEntryForm.logEntryId

  // hands the editor's last keystrokes to the form; set once there is an editor
  private var flushEditor: () => Unit = () => ()

  /** What was changed and not saved, for the page to carry over its own reload. */
  def unsavedDraft(): Option[LogEntryDraft] = {
    flushEditor()
    Some(currentDraft()).filter(_ != savedDraft)
  }

  // typed just before the page reloaded itself, so it goes back without asking
  carriedOver.foreach { draft =>
    restoreDraft(draft)
    if (!isNewEntry) displayAsEditVar.set(true)
  }

  private def draftOfferNote(draft: LogEntryDraft): HtmlElement =
    DraftOfferNote(
      message = "An unsaved log entry from an earlier edit was found.",
      text = draft.text,
      discardQuestion = "Discard the unsaved log entry?",
      modalFactory = modalFactory,
      onRestore = () => restoreDraft(draft),
      onDiscard = () => discardDraft()
    )

  lazy val saveSubmitter = Observer[LogEntryForm] { form =>
    val dto = LogEntryDto(
      id = form.logEntryId.getOrElse(UUID.randomUUID()),
      taskId = form.taskId,
      createdBy = accountService.get.get.id,
      createdAt = tgClock.currentInstant,
      latestVersion = UUID.randomUUID(),
      text = form.text,
      status = LogEntryStatus.withValue(form.status.toInt),
      updatedAt = tgClock.currentInstant,
      logDate = form.logDate
    )

    val refresh = (_: Any) => IO { forgetDraft(); router.route(router.currentPageSignal.now()) }
    val dates = selectedDatesVar.now()
    if (dates.size > 1) {
      val req = CreateLogEntriesBulkReq(form.taskId, form.text, dto.status, dates.toList.sorted)
      spinnerService
        .runWithSpinner(taskService.saveLogEntriesBulk(req))
        .toastMessageDto(LogEntryMoreDays.resultMessage)(refresh)
        .unsafeRunAndForget()
    } else
      spinnerService
        .runWithSpinner(taskService.saveLogEntry(dto))
        .toastMessageDto(_ => "Log Entry saved!")(refresh)
        .unsafeRunAndForget()
  }

  lazy val updateSubmitter = Observer[LogEntryForm] { form =>
    val dto = LogEntryDto(
      id = form.logEntryId.getOrElse(UUID.randomUUID()),
      taskId = form.taskId,
      createdBy = accountService.get.get.id,
      createdAt = tgClock.currentInstant,
      latestVersion = UUID.randomUUID(),
      text = form.text,
      status = LogEntryStatus.withValue(form.status.toInt),
      updatedAt = tgClock.currentInstant,
      logDate = form.logDate
    )

    spinnerService
      .runWithSpinner(taskService.updateLogEntry(dto))
      .toastMessageDto(_ => "Log Entry updated!")(_ =>
        IO { forgetDraft(); router.route(router.currentPageSignal.now()) }
      )
      .unsafeRunAndForget()
  }

  private def deleteLogEntry(logEntryId: UUID): Unit =
    modalFactory.plainModal(
      message = PlainTextModalMessage("Delete this log entry and all its versions? This cannot be undone."),
      title = "Delete log entry",
      variant = PlainModalVariant.Danger,
      confirmButtonMsg = "Yes, delete it",
      cancelButtonMsg = "Cancel"
    ) { close =>
      spinnerService
        .runWithSpinner(taskService.deleteLogEntry(logEntryId))
        .toastMessageCodeBlock("Log entry deleted!") {
          forgetDraft()
          router.route(router.currentPageSignal.now())
        }
        .unsafeRunAndForget()
      close()
    }

  /** The small danger icon button that deletes the saved entry, after a confirmation. */
  private def deleteButton: HtmlElement =
    button(
      typ("button"),
      cls(
        "text-fg-danger-strong bg-danger-soft border border-danger-subtle hover:bg-danger-medium " +
          "focus:ring-4 focus:ring-danger-subtle rounded-full w-6 h-6 inline-flex items-center justify-center focus:outline-none"
      ),
      aria.label("Delete"),
      title("Delete"),
      TgIcons.trashIcon("w-3 h-3"),
      onClick.mapToUnit --> (_ => formState.now().logEntryId.foreach(deleteLogEntry))
    )

  lazy val asEditElement = div(
    asDisplayEl(saveSubmitter, "Create", addShowToggle = false)
  )

  lazy val element =
    if (formState.now().logEntryId.isEmpty) asEditElement
    else asDisplayElement.amend(cls("mt-4"))

  lazy val asDisplayElement = div(
    div(
      child <-- displayAsEditVar.signal.map { displayAsEdit =>
        if (displayAsEdit) {
          asDisplayEl(updateSubmitter, "Update", addShowToggle = true)
        } else {
          div(
            {
              val state = formState.now()
              val status = LogEntryStatus.withValue(state.status.toInt)
              val date = LocalDate.parse(state.date)
              TgCard
                .headerNoFooter(
                  header = TgCard.CardHeader.html(
                    div(
                      LogEntryBadgeRow(
                        TgBadge(
                          text = tgDateFormater.asAmericanDateWithDayAbrv(date),
                          bordered = true,
                          color = TgBadgeColor.Gray
                        ).element,
                        TgBadge(text = status.toStringWithEmoji, color = status.badgeColor, bordered = true).element,
                        LogEntryMemberBadge(state.createdByName)
                      )
                    ),
                    TgCard.CardHeaderSize.H3
                  ),
                  body = TgCard.HtmlCardContent(
                    div(
                      tgMarkdown.toLaminarDiv(state.text),
                      div(
                        cls("flex justify-end gap-2 mt-2"),
                        copyButton(state.text),
                        deleteButton,
                        toggleEditButton("Edit", TgIcons.editIcon("w-3 h-3"))
                      )
                    )
                  )
                )
                .element
                // tighter than the card default, so the badges of the header fit in a narrow column
                .amend(cls("p-3!"))
            }
          )
        }
      }
    )
  )

  /** The small icon button that copies the text of the saved entry; a bubble above it confirms the copy. */
  private def copyButton(text: String): HtmlElement = {
    val copiedVar = Var(false)
    TgCopiedTooltip.wrap(
      copiedVar,
      button(
        typ("button"),
        cls(
          "text-fg-brand bg-neutral-primary border border-brand hover:bg-brand hover:text-white " +
            "focus:ring-4 focus:ring-brand-subtle rounded-full w-6 h-6 inline-flex items-center justify-center focus:outline-none"
        ),
        aria.label("Copy to clipboard"),
        title("Copy to clipboard"),
        TgIcons.copyIcon("w-3 h-3"),
        onClick.mapToUnit --> (_ => TgCopiedTooltip.copy(text, copiedVar))
      )
    )
  }

  /** The small icon button that switches an entry between its display and its edit form. */
  private def toggleEditButton(name: String, icon: SvgElement): HtmlElement =
    button(
      typ("button"),
      cls(
        "text-fg-brand bg-neutral-primary border border-brand hover:bg-brand hover:text-white " +
          "focus:ring-4 focus:ring-brand-subtle rounded-full w-6 h-6 inline-flex items-center justify-center focus:outline-none"
      ),
      aria.label(name),
      title(name),
      icon,
      onClick.mapToUnit --> { _ =>
        displayAsEditVar.update(displayAsEdit => !displayAsEdit)
      }
    )

  /** Tells for how many days a new entry is written; shown only when creating. */
  private lazy val datesSummary =
    div(cls("mb-4 text-sm text-body-subtle"), child.text <-- selectedDatesVar.signal.map(LogEntryMoreDays.note))

  private def asDisplayEl(submitter: Observer[LogEntryForm], buttonLabel: String, addShowToggle: Boolean) = {
    val isCreate = submitter == saveSubmitter

    // an entry that isn't saved yet is made by whoever is logged in
    val memberName = Option(formState.now().createdByName)
      .filter(_.nonEmpty)
      .orElse(accountService.get.map(LogEntryMemberBadge.nameOf))
      .getOrElse("")
    val activePopupVar: Var[Option[ActivePopup]] = Var(None)
    val highlightedVar: Var[Int] = Var(0)

    def currentStatusMatches: Seq[LogEntryStatus] =
      activePopupVar.now() match {
        case Some(ActivePopup.StatusOpen(query, _)) =>
          LogEntryStatus.values.filter(_.statusName.toLowerCase.contains(query.toLowerCase))
        case _ => Seq.empty
      }

    val triggerObserver = Observer[Option[WYSIWYGTriggerEvent]] {
      case Some(WYSIWYGTriggerEvent('@', _, consume)) =>
        activePopupVar.set(Some(ActivePopup.DateOpen(Some(consume))))
      case Some(WYSIWYGTriggerEvent('$', query, consume)) =>
        activePopupVar.set(Some(ActivePopup.StatusOpen(query, Some(consume))))
        highlightedVar.set(0)
      case Some(_) => ()
      case None    => activePopupVar.update(current => if (current.exists(_.viaTrigger)) None else current)
    }

    lazy val textEditor = formState.wysiwygSplitEditorSig(
      inputAndUpdater = selectorAndUpdaterMacro(_.text),
      labelValue = "",
      minWidthRem = 30,
      minHeightRem = 20,
      triggerChars = Set('@', '$'),
      onTriggerChange = triggerObserver,
      onEditorKeyDown = handleEditorKeyDown,
      bannerSlot = draftOfferVar.signal.map(_.map(draftOfferNote))
    )

    flushEditor = () => textEditor.flush()

    /** Mirrors `CreateTaskQuick`'s `onInputKeyDown`: the editor keeps focus throughout, so typing a query and
      * navigating it with arrow keys both work from the same keydown stream — unlike a popup that grabs focus for
      * itself, which would stop the editor from ever seeing another keystroke to type with.
      */
    def handleEditorKeyDown(event: dom.KeyboardEvent): Unit =
      activePopupVar.now() match {
        case Some(ActivePopup.StatusOpen(_, consumeOpt)) =>
          val matches = currentStatusMatches
          event.key match {
            case "ArrowDown" if matches.nonEmpty =>
              event.preventDefault()
              highlightedVar.update(index => (index + 1) % matches.size)
            case "ArrowUp" if matches.nonEmpty =>
              event.preventDefault()
              highlightedVar.update(index => (index - 1 + matches.size) % matches.size)
            case "Enter" if matches.nonEmpty =>
              event.preventDefault()
              val chosen = matches(highlightedVar.now())
              formState.update(_.copy(status = chosen.value.toString))
              consumeOpt.foreach(consume => consume())
              activePopupVar.set(None)
              textEditor.focus()
            case "Escape" if consumeOpt.isEmpty =>
              // a click-opened popup has no token for the editor's own Escape handling to dismiss
              event.preventDefault()
              activePopupVar.set(None)
            case _ => ()
          }
        // DateOpen's Escape is handled inside CalendarPickerPopup's own input, via its `onClose`
        case _ => ()
      }

    def dateBadge: HtmlElement =
      div(
        cls("relative flex"),
        child <-- formState.signal
          .map(_.date)
          .distinct
          .combineWith(selectedDatesVar.signal)
          .map { case (dateStr, dates) =>
            val date = Try(LocalDate.parse(dateStr)).getOrElse(tgClock.currentDate())
            val moreDays = if (isCreate && dates.size > 1) s" +${dates.size - 1}" else ""
            TgBadge(
              text = tgDateFormater.asAmericanDateWithDayAbrv(date) + moreDays,
              bordered = true,
              color = TgBadgeColor.Gray
            ).element
              .amend(
                cls("cursor-pointer"),
                cls("ring-2 ring-blue-400") <-- activePopupVar.signal
                  .map(_.exists(_.isInstanceOf[ActivePopup.DateOpen])),
                // stopPropagation keeps this click from reaching CalendarPickerPopup's own outside-click listener,
                // which mounts (and starts listening) synchronously within this same click when the popup opens
                onClick.stopPropagation.mapToUnit --> { _ =>
                  val closing = activePopupVar.now().contains(ActivePopup.DateOpen(None))
                  activePopupVar.set(if (closing) None else Some(ActivePopup.DateOpen(None)))
                  // opening hands focus to the popup's own input instead (see CalendarPickerPopup's onMountCallback)
                  if (closing) textEditor.focus()
                }
              )
          },
        child.maybe <-- activePopupVar.signal.map {
          case Some(ActivePopup.DateOpen(consumeOpt)) =>
            val currentDate = Try(LocalDate.parse(formState.now().date)).getOrElse(tgClock.currentDate())
            val (taskStartDate, taskEndDate) = taskDates()
            def closePopup(): Unit = {
              activePopupVar.set(None)
              textEditor.focus()
            }
            if (isCreate)
              Some(
                MultiCalendarPickerPopup(
                  initialMonth = currentDate,
                  today = tgClock.currentDate(),
                  tgDateFormater = tgDateFormater,
                  selected = selectedDatesVar.now(),
                  minDate = Some(taskStartDate),
                  maxDate = taskEndDate,
                  isDisabled = day => !LogEntryCalendarComponent.isWorkDay(day, workDays) || takenDates.contains(day),
                  dayMarkerEmoji = day => takenDates.get(day).map(_.emoji),
                  maxSelected = LogEntryDays.MaxDays,
                  minSelected = 1,
                  onConfirm = days => {
                    selectedDatesVar.set(days)
                    formState.update(_.copy(date = days.min.toString))
                    consumeOpt.foreach(consume => consume())
                  },
                  onClose = () => closePopup()
                ).element
              )
            else
              Some(
                CalendarPickerPopup(
                  initialMonth = currentDate,
                  today = tgClock.currentDate(),
                  tgDateFormater = tgDateFormater,
                  selected = Some(currentDate),
                  minDate = Some(taskStartDate),
                  maxDate = taskEndDate,
                  isDisabled = day => !LogEntryCalendarComponent.isWorkDay(day, workDays) || takenDates.contains(day),
                  dayMarkerEmoji = day => takenDates.get(day).map(_.emoji),
                  onPick = day => {
                    formState.update(_.copy(date = day.toString))
                    consumeOpt.foreach(consume => consume())
                  },
                  onClose = () => {
                    activePopupVar.set(None)
                    textEditor.focus()
                  }
                ).element
              )
          case _ => None
        }
      )

    def statusBadge: HtmlElement =
      div(
        cls("relative flex"),
        child <-- formState.signal.map(_.status).distinct.map { statusStr =>
          val status = LogEntryStatus.withValue(statusStr.toInt)
          TgBadge(text = status.toStringWithEmoji, color = status.badgeColor, bordered = true).element
            .amend(
              cls("cursor-pointer"),
              cls("ring-2 ring-blue-400") <-- activePopupVar.signal
                .map(_.exists(_.isInstanceOf[ActivePopup.StatusOpen])),
              onClick.mapToUnit --> { _ =>
                activePopupVar.update {
                  case Some(ActivePopup.StatusOpen(_, None)) => None
                  case _                                     => Some(ActivePopup.StatusOpen("", None))
                }
                highlightedVar.set(0)
                textEditor.focus()
              }
            )
        },
        child.maybe <-- activePopupVar.signal.map {
          case Some(ActivePopup.StatusOpen(query, consumeOpt)) =>
            val matches = LogEntryStatus.values.filter(_.statusName.toLowerCase.contains(query.toLowerCase))
            Some(
              QuickOptionsPopup(
                options = matches.map(status =>
                  QuickOption(
                    id = status.value.toString,
                    label = status.toStringWithEmoji,
                    description = status.description,
                    isSelected = formState.now().status == status.value.toString,
                    badgeColor = Some(status.badgeColor)
                  )
                ),
                isHighlighted = index => highlightedVar.signal.map(_ == index),
                onChoose = option => {
                  formState.update(_.copy(status = option.id))
                  consumeOpt.foreach(consume => consume())
                  activePopupVar.set(None)
                  textEditor.focus()
                },
                widthCls = "w-96"
              ).element
            )
          case _ => None
        }
      )

    TgCard
      .headerNoFooter(
        header = TgCard.CardHeader.html(
          div(
            cls("flex"),
            justifyContent.spaceBetween, // TODO: fix this
            div("Status for the day"),
            if (addShowToggle) {
              div(cls("flex gap-2"), deleteButton, toggleEditButton("Show", TgIcons.eyeIcon("w-3 h-3")))
            } else div()
          ),
          TgCard.CardHeaderSize.H3
        ),
        body = TgCard.HtmlCardContent(
          div(
            form(
              onSubmit.preventDefault.mapTo(formState.now()) --> submitter,
              formState.signal.combineWith(selectedDatesVar.signal).changes --> (_ => saveDraft()),
              onUnmountCallback { _ =>
                textEditor.flush()
                saveDraft()
              },
              LogEntryBadgeRow(dateBadge, statusBadge, LogEntryMemberBadge(memberName)).amend(cls("mb-2")),
              textEditor.htmlElement.amend(cls("mb-1")),
              p(cls("mt-1 mb-4 text-xs text-body-subtle"), "@ date  $ status"),
              if (isCreate) datesSummary else emptyNode,
              div(
                cls("flex justify-end"),
                button(cls(TgHtmlButton.tailwindSmallButton), buttonLabel)
              )
            )
          )
        )
      )
      .element
//      .amend(heightAndWidthFitContent)

  }

}
