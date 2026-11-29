package com.togger.ui.project

import com.raquo.laminar.api.L._
import com.togger.common.TgClock
import com.togger.dto.FindMilestoneResp
import com.togger.dto.FindMilestoneStepResp
import com.togger.dto.FindTaskRespFull
import com.togger.routes.FrontendPage
import com.togger.routes.Pages.EditTaskPage
import com.togger.routes.TgRouter
import com.togger.ui.task.TaskProgressComponent
import com.togger.ui.task.TgDateFormater
import com.togger.ui.task.bulk.BulkTaskCard

import java.time.DayOfWeek

/** A task as the active tasks of the project home list it: its name linked to its page with its labels and progress,
  * and its badges under them. Clicking the task previews it.
  *
  * @param milestones
  *   to name the milestone of the task in its badges; empty where the milestone is already known
  * @param steps
  *   to name the step of the task in its badges
  * @param showAssignee
  *   the assignee of the task in its badges, left out where the tasks are of one member
  */
class TaskListItem(
  router: TgRouter[FrontendPage],
  tgDateFormater: TgDateFormater,
  tgClock: TgClock,
  milestones: Seq[FindMilestoneResp],
  steps: Seq[FindMilestoneStepResp],
  workDays: Set[DayOfWeek],
  showAssignee: Boolean,
  onPreview: FindTaskRespFull => Unit
) {

  def apply(task: FindTaskRespFull): HtmlElement =
    li(
      cls("mb-2 p-2 border border-default rounded-base bg-neutral-primary-soft shadow-md"),
      cls("cursor-pointer hover:bg-neutral-tertiary"),
      onClick.mapToUnit --> (_ => onPreview(task)),
      div(
        cls("flex items-start gap-2 mb-1"),
        div(
          cls("flex flex-wrap items-center gap-2 min-w-0 flex-1"),
          a(
            cls("max-w-full min-w-0 text-fg-brand hover:underline cursor-pointer [overflow-wrap:anywhere]"),
            task.name,
            router.navigateTo(EditTaskPage(task.projectId, task.id)),
            // the link goes to the task, not to its preview
            onClick.stopPropagation.mapToUnit --> Observer.empty
          ),
          BulkTaskCard.readOnlyRow(ProjectHomeStats.labelBadges(task)),
          TaskProgressComponent
            .fromDescription(Val(task.description), ringSizeCls = "w-3 h-3", textSizeCls = "text-xs")
            .element
            .amend(cls("self-center leading-none"))
        )
      ),
      BulkTaskCard.readOnlyRow(
        ProjectHomeStats.taskBadges(
          task,
          milestones,
          steps,
          showAssignee,
          tgClock.currentDate(),
          workDays,
          tgDateFormater.asAmericanDate
        )
      )
    )
}
