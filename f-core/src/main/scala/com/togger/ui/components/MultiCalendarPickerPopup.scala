package com.togger.ui.components

import com.raquo.laminar.api.L._
import com.raquo.laminar.nodes.ReactiveSvgElement
import com.togger.components.button.TgHtmlButton
import com.togger.ui.auth.TgHtmlTypes.HtmlDiv
import com.togger.ui.organization.TgIcons
import com.togger.ui.task.TgDateFormater
import org.scalajs.dom
import org.scalajs.dom.SVGSVGElement

import java.time.LocalDate

/** A month-grid calendar in which several days are picked: a click on a free day toggles it, or with "Range" chosen two
  * clicks add every free day from the first to the second (see [[DaySelection.clickRange]]). A day that `isDisabled`,
  * or lies outside `minDate`/`maxDate`, can't be picked. Nothing is reported until "OK", which calls `onConfirm` with
  * every picked day and then `onClose`; "Cancel", Escape and an outside click call `onClose` only. Like
  * [[CalendarPickerPopup]] it is dropped into a popup slot the caller owns.
  *
  * @param minSelected
  *   "OK" stays disabled until at least this many days are picked.
  * @param dayMarkerEmoji
  *   an optional emoji under a day's number, e.g. the status of an existing log entry on a day that can't be picked.
  * @param maxSelected
  *   at most this many days can be picked; the rest of the free days are disabled once it is reached.
  */
case class MultiCalendarPickerPopup(
  initialMonth: LocalDate,
  today: LocalDate,
  tgDateFormater: TgDateFormater,
  onConfirm: Set[LocalDate] => Unit,
  onClose: () => Unit,
  selected: Set[LocalDate] = Set.empty,
  minDate: Option[LocalDate] = None,
  maxDate: Option[LocalDate] = None,
  isDisabled: LocalDate => Boolean = _ => false,
  dayMarkerEmoji: LocalDate => Option[String] = _ => None,
  maxSelected: Int = Int.MaxValue,
  minSelected: Int = 0
) {

  private val monthVar = Var(initialMonth.withDayOfMonth(1))
  private val rangeVar = Var(false)
  private val selectionVar = Var(DaySelection(selected.filter(isPickable), maxPicked = maxSelected))

  private def isPickable(day: LocalDate): Boolean =
    !minDate.exists(day.isBefore) && !maxDate.exists(day.isAfter) && !isDisabled(day)

  private def click(day: LocalDate): Unit =
    selectionVar.update(_.click(day, rangeVar.now(), isPickable))

  private def setRange(range: Boolean): Unit = {
    rangeVar.set(range)
    selectionVar.update(_.dropAnchor)
  }

  private def confirm(): Unit = {
    onConfirm(selectionVar.now().picked)
    onClose()
  }

  val element: HtmlDiv =
    div(
      cls(
        "absolute z-10 mt-1 w-64 p-3 bg-neutral-primary-medium border border-default-medium rounded-base shadow-lg"
      ),
      onMountBind { ctx =>
        val rootNode = ctx.thisNode.ref
        documentEvents(_.onClick)
          .filter(event => !rootNode.contains(event.target.asInstanceOf[dom.Node]))
          .mapToUnit --> (_ => onClose())
      },
      onMountBind(_ => documentEvents(_.onKeyDown).filter(_.key == "Escape").mapToUnit --> (_ => onClose())),
      headerRow,
      rangeControls,
      weekdayRow,
      div(
        cls("grid grid-cols-7 gap-1"),
        children <-- monthVar.signal.combineWith(selectionVar.signal).map { case (month, selection) =>
          daysOf(month, selection)
        }
      ),
      actionButtons
    )

  private def headerRow: HtmlDiv =
    div(
      cls("flex items-center justify-between mb-2"),
      navButton(TgIcons.chevronLeftIcon, "Previous month", () => monthVar.update(_.minusMonths(1))),
      div(
        cls("text-sm font-semibold text-heading"),
        child.text <-- monthVar.signal.map(month => s"${tgDateFormater.monthName(month)} ${month.getYear}")
      ),
      navButton(TgIcons.chevronRightIcon, "Next month", () => monthVar.update(_.plusMonths(1)))
    )

  private def rangeControls: HtmlDiv =
    div(
      cls("flex flex-col gap-1 mb-2"),
      TwoWaySwitch.dayRange(rangeVar.signal, setRange),
      child.maybe <-- rangeVar.signal.combineWith(selectionVar.signal).map { case (range, selection) =>
        Option.when(range)(p(cls("text-xs text-body-subtle"), selection.rangeHint))
      }
    )

  private def navButton(
    icon: String => ReactiveSvgElement[SVGSVGElement],
    label: String,
    action: () => Unit
  ): HtmlElement =
    button(
      `type`("button"),
      aria.label(label),
      cls("p-1 rounded-base text-heading hover:bg-neutral-tertiary-medium cursor-pointer"),
      onClick.stopPropagation.mapToUnit --> (_ => action()),
      icon("w-4 h-4")
    )

  private def weekdayRow: HtmlDiv =
    div(
      cls("grid grid-cols-7 gap-1 mb-1"),
      Seq("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")
        .map(label => div(cls("text-xs font-semibold text-center text-body-subtle"), label))
    )

  private def daysOf(month: LocalDate, selection: DaySelection): Seq[HtmlElement] = {
    val leadingDays = month.getDayOfWeek.getValue - 1
    val gridStart = month.minusDays(leadingDays.toLong)
    val totalCells = ((leadingDays + month.lengthOfMonth() + 6) / 7) * 7
    (0 until totalCells).map { offset =>
      val day = gridStart.plusDays(offset.toLong)
      dayCell(day, selection, inCurrentMonth = day.getMonthValue == month.getMonthValue && day.getYear == month.getYear)
    }
  }

  private def dayCell(day: LocalDate, selection: DaySelection, inCurrentMonth: Boolean): HtmlElement = {
    val picked = selection.picked.contains(day)
    val pickable = isPickable(day) && (picked || selection.picked.size < maxSelected)
    val startsRange = selection.anchor.contains(day)
    val emoji: String = dayMarkerEmoji(day).getOrElse("")
    button(
      `type`("button"),
      cls("flex flex-col items-center justify-center gap-1 rounded-base p-1"),
      cls(
        if (picked) "bg-brand text-white font-semibold"
        else if (!pickable) "cursor-not-allowed text-fg-disabled"
        else "cursor-pointer hover:bg-neutral-tertiary-medium"
      ),
      cls(if (!picked && pickable) (if (inCurrentMonth) "text-heading" else "text-fg-disabled") else ""),
      cls(if (day == today && !picked) "font-bold" else ""),
      cls(if (day == today && !picked && !startsRange) "ring-1 ring-brand-subtle" else ""),
      cls(if (startsRange) "ring-2 ring-brand" else ""),
      disabled(!pickable),
      aria.pressed(picked.toString),
      // the grid is rebuilt on every toggle, which detaches this button mid-click; stopPropagation keeps the root's
      // outside-click listener from seeing a detached target and closing the popup (as in CalendarPickerPopup)
      onClick.stopPropagation.mapToUnit --> (_ => if (pickable) click(day)),
      div(cls("text-xs"), day.getDayOfMonth.toString),
      // always rendered, blank on an unmarked day, so every cell reserves the same height
      div(cls("text-xs leading-none"), emoji)
    )
  }

  private def actionButtons: HtmlDiv =
    div(
      cls("flex items-center justify-between mt-3"),
      div(
        cls("text-xs text-body-subtle"),
        child.text <-- selectionVar.signal.map(selection =>
          if (selection.isEmpty) "No days picked" else s"${selection.picked.size} picked"
        )
      ),
      div(
        cls("flex gap-2"),
        button(
          `type`("button"),
          cls(
            "text-xs font-medium text-body bg-neutral-secondary-medium border border-default-medium " +
              "hover:bg-neutral-tertiary-medium rounded-base px-3 py-1.5 cursor-pointer"
          ),
          onClick.stopPropagation.mapToUnit --> (_ => onClose()),
          "Cancel"
        ),
        TgHtmlButton
          .extraSmall("OK")
          .amend(
            cls("disabled:opacity-50 disabled:cursor-not-allowed"),
            disabled <-- selectionVar.signal.map(_.picked.size < minSelected),
            onClick.stopPropagation.mapToUnit --> (_ => confirm())
          )
      )
    )
}
