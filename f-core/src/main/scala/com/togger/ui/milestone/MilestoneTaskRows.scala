package com.togger.ui.milestone

import com.raquo.laminar.api.L._
import com.togger.chart.ChartColor
import com.togger.chart.TaskStatusChartable
import com.togger.dto.FindTaskRespFull
import com.togger.dto.FindTaskStatusResp
import com.togger.ui.components.TaskStatusBadgeColor.TaskStatusBadgeColorOps
import com.togger.ui.components.TgBadge
import com.togger.ui.timebox.DaysProgress
import com.togger.ui.timebox.TimeboxReviewStats

import java.time.DayOfWeek
import java.time.LocalDate

/** The task counts of a milestone as a stacked bar per row: one for the total first, then one for each team member. A
  * bar has a segment for each status the row has tasks in, as wide as its share and labelled with the number of tasks.
  */
object MilestoneTaskRows {

  private def segment(status: FindTaskStatusResp, count: Int): HtmlElement = {
    val color = TaskStatusChartable.of(status.name).chartColor
    // the dark shade of Dark is hardly visible on a dark background, and white text is hard to read on yellow
    val fill = if (color == ChartColor.Dark) ChartColor.Gray.light else color.dark
    val textCls = if (color == ChartColor.Yellow || color == ChartColor.Dark) "text-black" else "text-white"
    val tip = s"${status.badgeText}: $count"
    div(
      cls("flex items-center justify-center min-w-6 text-xs font-semibold"),
      cls(textCls),
      styleAttr(s"flex: $count 1 0; background-color: $fill"),
      title(tip),
      aria.label(tip),
      count.toString
    )
  }

  private def row(
    name: String,
    tasks: Seq[FindTaskRespFull],
    statuses: Seq[FindTaskStatusResp],
    workDays: DaysProgress,
    rowCls: String
  ): HtmlElement = {
    val progress = TimeboxReviewStats.tasksProgress(tasks)
    div(
      cls("flex items-center gap-3 px-2 py-1.5 rounded-base text-sm"),
      cls(rowCls),
      div(cls("w-32 shrink-0 truncate font-semibold text-heading"), title(name), name),
      div(
        cls("flex flex-1 min-w-48 h-5 gap-0.5 overflow-hidden rounded-full bg-neutral-quaternary"),
        statuses.flatMap { status =>
          Some(tasks.count(_.taskStatus.id == status.id)).filter(_ > 0).map(segment(status, _))
        }
      ),
      div(cls("w-24 shrink-0 text-right text-heading"), s"${progress.done} / ${progress.total} done"),
      div(
        cls("w-32 shrink-0 text-right text-xs text-body"),
        title(s"${workDays.elapsed} days worked, ${workDays.left} days of work left"),
        s"${workDays.left} work days left"
      )
    )
  }

  def apply(
    tasks: Seq[FindTaskRespFull],
    statuses: Seq[FindTaskStatusResp],
    today: LocalDate,
    workDays: Set[DayOfWeek]
  ): HtmlElement = {
    val usedStatuses = statuses.filter(status => tasks.exists(_.taskStatus.id == status.id))

    def workDaysOf(rowTasks: Seq[FindTaskRespFull]): DaysProgress =
      TimeboxReviewStats.workDaysProgress(rowTasks, today, workDays)

    div(
      cls("p-3 border border-default rounded-base shadow-md"),
      div(
        cls("flex flex-wrap items-center gap-1.5 mb-2"),
        usedStatuses.map(status =>
          TgBadge(text = status.badgeText, color = status.badgeColor, bordered = true).element
            .amend(cls("text-[10px]!"))
        )
      ),
      div(
        cls("overflow-x-auto"),
        div(
          cls("flex flex-col gap-2 min-w-fit"),
          row("Total", tasks, usedStatuses, workDaysOf(tasks), ""),
          // sets the total apart from the people it adds up
          div(cls("border-t-2 border-default-medium")),
          TimeboxReviewStats.tasksPerMember(tasks).zipWithIndex.map { case ((member, memberTasks), index) =>
            val stripeCls = if (index % 2 == 0) "" else "bg-neutral-secondary-medium"
            row(member.fold("Unassigned")(_.fullName), memberTasks, usedStatuses, workDaysOf(memberTasks), stripeCls)
          }
        )
      )
    )
  }
}
