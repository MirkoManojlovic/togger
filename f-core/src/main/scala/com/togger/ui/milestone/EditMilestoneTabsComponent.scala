package com.togger.ui.milestone

import com.raquo.laminar.api.L._
import com.togger.routes.FrontendPage
import com.togger.routes.Pages.EditMilestonePage
import com.togger.routes.Pages.EditMilestoneStepsPage
import com.togger.routes.Pages.MilestoneReviewPage
import com.togger.routes.Pages.MilestoneSummaryPage
import com.togger.routes.TgRouter
import com.togger.ui.components.TgTab
import com.togger.ui.components.TgTabs

import java.util.UUID

/** The edit page of a milestone: its basic information, its steps, its review and its summaries, one tab each. The
  * selected tab is part of the URL (a page per tab), so a reload stays on it: a click on another tab routes to that
  * tab's page.
  */
class EditMilestoneTabsComponent(
  router: TgRouter[FrontendPage],
  projectId: UUID,
  milestoneId: UUID,
  selectedTab: String,
  basicInformation: HtmlElement,
  steps: HtmlElement,
  review: HtmlElement,
  summaries: HtmlElement
) {

  private val selectedTabVar = Var(selectedTab)

  private def pageOf(tabId: String): FrontendPage =
    tabId match {
      case EditMilestoneTabsComponent.StepsTabId     => EditMilestoneStepsPage(projectId, milestoneId)
      case EditMilestoneTabsComponent.ReviewTabId    => MilestoneReviewPage(projectId, milestoneId)
      case EditMilestoneTabsComponent.SummariesTabId => MilestoneSummaryPage(projectId, milestoneId)
      case _                                         => EditMilestonePage(projectId, milestoneId)
    }

  val element: HtmlElement =
    new TgTabs(
      Seq(
        TgTab(EditMilestoneTabsComponent.BasicInformationTabId, "Basic Information", basicInformation),
        TgTab(EditMilestoneTabsComponent.StepsTabId, "Steps", steps),
        TgTab(EditMilestoneTabsComponent.ReviewTabId, "Review", review),
        TgTab(EditMilestoneTabsComponent.SummariesTabId, "Summaries", summaries)
      ),
      selectedTabVar
    ).element.amend(
      cls("w-full"),
      selectedTabVar.signal.changes.filter(_ != selectedTab) --> (tabId => router.route(pageOf(tabId)))
    )
}

object EditMilestoneTabsComponent {
  val BasicInformationTabId = "basic-information"
  val StepsTabId = "steps"
  val ReviewTabId = "review"
  val SummariesTabId = "summaries"
}
