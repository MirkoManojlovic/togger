package com.togger.ui.components

import com.raquo.laminar.api.L._
import com.togger.ui.auth.TgHtmlTypes.HtmlDiv

/** A small segmented control with two choices, e.g. "View | Select days". `on` is true while the second one is chosen.
  */
object TwoWaySwitch {

  def apply(
    ariaLabel: String,
    offLabel: String,
    onLabel: String,
    on: Signal[Boolean],
    onSelect: Boolean => Unit
  ): HtmlDiv = {
    def segment(label: String, value: Boolean): HtmlElement = {
      val active = on.map(_ == value).distinct
      button(
        `type`("button"),
        cls("flex-1 px-2 py-0.5 text-[11px] leading-4 whitespace-nowrap cursor-pointer"),
        cls("bg-brand-soft font-semibold text-fg-brand") <-- active,
        cls("bg-neutral-secondary-medium text-body hover:bg-neutral-tertiary-medium") <-- active.map(!_),
        aria.pressed <-- active.map(_.toString),
        label,
        // a popup that closes on an outside click must not see this one
        onClick.stopPropagation.mapToUnit --> (_ => onSelect(value))
      )
    }

    div(
      cls("flex w-full overflow-hidden rounded-base border border-default-medium"),
      role("group"),
      aria.label(ariaLabel),
      segment(offLabel, value = false),
      segment(onLabel, value = true)
    )
  }

  /** "Pick days | Range": whether a click picks one day or an end of a range. */
  def dayRange(range: Signal[Boolean], onSelect: Boolean => Unit): HtmlDiv =
    apply("How days are picked", "Pick days", "Range", range, onSelect)
}
