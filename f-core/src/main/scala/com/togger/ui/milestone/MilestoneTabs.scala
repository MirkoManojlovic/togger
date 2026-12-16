package com.togger.ui.milestone

import com.raquo.laminar.api.L._
import com.togger.dto.FindMilestoneSummaryResp
import com.togger.markdown.TgMarkdown
import com.togger.ui.components.TgBadge
import com.togger.ui.components.TgBadgeColor
import com.togger.ui.components.TgTab
import com.togger.ui.components.TgTabs
import com.togger.ui.task.DateEmoji
import com.togger.ui.task.TgDateFormater

import java.time.DayOfWeek

/** The tabs of a milestone: its status, and its summaries with one tab each. With `steps` they are the steps, the stats
  * (the status) and the summaries, in that order.
  */
class MilestoneTabs(tgDateFormater: TgDateFormater, tgMarkdown: TgMarkdown) {

  private val StepsTab = "steps"
  private val StatusTab = "status"
  private val SummaryTab = "milestone-summary"

  private def dateBadge(label: String, date: java.time.LocalDate): HtmlElement =
    TgBadge(
      text = s"$label ${tgDateFormater.asAmericanDateWithDayAbrv(date)}",
      color = TgBadgeColor.Gray,
      bordered = true
    ).element

  private def summaryContent(summary: FindMilestoneSummaryResp, workDays: Signal[Set[DayOfWeek]]): HtmlElement =
    div(
      div(
        cls("flex flex-wrap items-center gap-1.5 mb-2"),
        dateBadge(DateEmoji.Start, summary.startDate),
        dateBadge(DateEmoji.Due, summary.endDate)
      ),
      MilestoneSummaryRangeCalendar
        .element(Val(summary.startDate.toString -> summary.endDate.toString), workDays)
        .amend(cls("mb-3")),
      Option.when(summary.summary.nonEmpty)(tgMarkdown.toLaminarDiv(summary.summary))
    )

  // One tab per summary, newest first; the selected tab survives the summaries being reloaded.
  private def summaryTabs(
    summaries: Seq[FindMilestoneSummaryResp],
    workDays: Signal[Set[DayOfWeek]],
    selectedVar: Var[String]
  ): HtmlElement =
    if (summaries.isEmpty) div(cls("text-sm text-body"), "No summaries yet.")
    else
      new TgTabs(
        summaries.map { summary =>
          TgTab(
            id = summary.id.toString,
            label =
              s"${DateEmoji.Start} ${tgDateFormater.asAmericanDate(summary.startDate)} - ${DateEmoji.Due} ${tgDateFormater
                  .asAmericanDate(summary.endDate)}",
            content = summaryContent(summary, workDays)
          )
        },
        selectedVar
      ).element

  def apply(
    status: HtmlElement,
    summaries: Signal[Seq[FindMilestoneSummaryResp]],
    workDays: Signal[Set[DayOfWeek]],
    steps: Option[HtmlElement] = None
  ): HtmlElement = {
    val selectedTabVar = Var(steps.fold(StatusTab)(_ => StepsTab))
    val selectedSummaryVar = Var("")
    new TgTabs(
      steps.map(TgTab(StepsTab, "Steps", _)).toSeq ++ Seq(
        TgTab(id = StatusTab, label = steps.fold("Status")(_ => "Stats"), content = status),
        TgTab(
          id = SummaryTab,
          label = steps.fold("Milestone summary")(_ => "Summaries"),
          content = div(child <-- summaries.map(summaryTabs(_, workDays, selectedSummaryVar)))
        )
      ),
      selectedTabVar
    ).element
  }
}
