package com.togger.ui.components

import com.raquo.laminar.api.L._
import com.togger.ui.auth.TgHtmlTypes.HtmlDiv
import com.togger.ui.task.TgDateFormater

import java.time.LocalDate

/** Says what the next click does while ranges are picked: asks for the start date, then names the one picked in a
  * banner. Both have the same height, so what is below never moves between the two clicks.
  */
object RangeHint {

  def apply(anchor: Signal[Option[LocalDate]], tgDateFormater: TgDateFormater): HtmlDiv =
    div(
      cls("flex h-12 items-center"),
      child <-- anchor.distinct.map {
        case None        => p(cls("text-xs text-body-subtle"), "Click the start date")
        case Some(start) => banner(tgDateFormater.asAmericanDateWithDayAbrv(start))
      }
    )

  private def banner(start: String): HtmlElement =
    div(
      cls("flex h-full w-full flex-col justify-center rounded-base border border-brand bg-brand-soft px-2"),
      cls("text-[11px] leading-4 text-heading"),
      role("status"),
      div("Start: ", b(start)),
      div("Now click the end date")
    )
}
