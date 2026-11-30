package com.togger.ui.components

import com.raquo.laminar.api.L._
import com.togger.ui.auth.TgHtmlTypes.HtmlDiv

import java.time.LocalDate

/** What goes under a calendar to pick several days on it: the "Select days" toggle, a hint, the quick picks, how many
  * days are picked and Apply / Clear. It knows nothing of what Apply does: the caller gets the picked days.
  *
  * @param canApply
  *   false while there is nothing to apply yet; `applyHint` then tells the user what to do first.
  */
class DaySelectionPanel(
  selection: DaySelectionState,
  chips: Signal[List[DayChip]],
  canApply: Signal[Boolean],
  applyHint: String,
  onApply: Set[LocalDate] => Unit
) {

  private val buttonCls =
    "text-body bg-neutral-secondary-medium border border-default-medium hover:bg-neutral-tertiary-medium " +
      "font-medium leading-4 rounded-base text-[11px] px-2 py-0.5 cursor-pointer"

  private def pickedCount: Signal[Int] = selection.selectionVar.signal.map(_.picked.size)

  val element: HtmlDiv =
    div(
      // as wide as the calendar above it, however narrow that is
      styleAttr := "width: 0; min-width: 100%;",
      cls("flex flex-col gap-1.5"),
      modeSwitch,
      child.maybe <-- selection.modeVar.signal.map(on => Option.when(on)(selectingControls))
    )

  /** "View | Select days": what a click on the calendar does. Back to "View" drops the days picked. */
  private def modeSwitch: HtmlDiv =
    div(
      cls("flex w-full overflow-hidden rounded-base border border-default-medium"),
      role("group"),
      aria.label("What a click on a day does"),
      segment("View", selecting = false),
      segment("Select days", selecting = true)
    )

  private def segment(label: String, selecting: Boolean): HtmlElement = {
    val active = selection.modeVar.signal.map(_ == selecting).distinct
    button(
      `type`("button"),
      cls("flex-1 px-2 py-0.5 text-[11px] leading-4 whitespace-nowrap cursor-pointer"),
      cls("bg-brand-soft font-semibold text-fg-brand") <-- active,
      cls("bg-neutral-secondary-medium text-body hover:bg-neutral-tertiary-medium") <-- active.map(!_),
      aria.pressed <-- active.map(_.toString),
      label,
      onClick.mapToUnit --> (_ =>
        if (selecting) selection.modeVar.set(true) else if (selection.modeVar.now()) selection.turnOff()
      )
    )
  }

  private def selectingControls: HtmlDiv =
    div(
      cls("flex flex-col gap-1.5"),
      p(
        cls("text-[11px] leading-4 text-body-subtle"),
        "Click days on the calendar or use a quick pick, then press Apply."
      ),
      div(
        cls("flex flex-wrap gap-1"),
        children <-- chips.map(_.map { chip =>
          button(
            `type`("button"),
            cls(buttonCls),
            title(s"${chip.days.size} days"),
            chip.label,
            onClick.mapToUnit --> (_ => selection.selectionVar.update(_.replaceWith(chip.days, selection.selectable())))
          )
        })
      ),
      div(
        cls("flex flex-wrap items-center gap-1"),
        span(
          cls("me-auto text-[11px] text-body-subtle"),
          child.text <-- pickedCount.map(n => if (n == 1) "1 day picked" else s"$n days picked")
        ),
        button(
          `type`("button"),
          cls(buttonCls),
          disabled <-- pickedCount.map(_ == 0),
          "Clear",
          onClick.mapToUnit --> (_ => selection.selectionVar.update(_.clear))
        ),
        button(
          `type`("button"),
          cls(buttonCls, "disabled:opacity-50 disabled:cursor-not-allowed"),
          cls("bg-brand! text-white! border-transparent!"),
          disabled <-- canApply.combineWith(pickedCount).map { case (can, n) => !can || n == 0 },
          "Apply",
          onClick.mapToUnit --> (_ => onApply(selection.selectionVar.now().picked))
        )
      ),
      child.maybe <-- canApply.map(can =>
        Option.unless(can)(p(cls("text-[11px] leading-4 text-body-subtle"), applyHint))
      )
    )
}
