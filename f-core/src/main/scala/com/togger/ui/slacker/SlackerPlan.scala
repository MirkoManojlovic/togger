package com.togger.ui.slacker

import com.togger.dto.FindTaskRespFull
import com.togger.logentry.LogEntryStatus
import com.togger.ui.teamdaily.TeamDailyEntryDraft
import com.togger.ui.teamdaily.TeamDailyPlan
import com.togger.ui.teamdaily.TeamDailyStatusOrder
import com.togger.ui.teamdaily.TeamDailyTaskPlan

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID

sealed trait SlackerPosition
object SlackerPosition {
  case object ChooseTasks extends SlackerPosition
  case class Fill(taskId: UUID, date: LocalDate) extends SlackerPosition
  case object Review extends SlackerPosition
}

case class SlackerEntryKey(taskId: UUID, date: LocalDate)

/** Narrows the slacker to one task of a project and to the days up to `until`, as when a task is being closed. */
case class SlackerScope(taskId: UUID, projectId: UUID, until: LocalDate)

/** What the slacker asks for: the open tasks of the user, in status order, with every day still to log. */
object SlackerPlan {

  def build(
    tasks: Seq[FindTaskRespFull],
    me: UUID,
    workDays: Set[DayOfWeek],
    today: LocalDate
  ): Seq[TeamDailyTaskPlan] =
    tasks
      .filter(_.assignedTo.exists(_.id == me))
      .flatMap(task => TeamDailyStatusOrder.rank(task.taskStatus.name).map(rank => rank -> task))
      .sortBy { case (rank, task) => (rank, task.name) }
      .map { case (_, task) => withUpcomingDays(taskPlan(task, workDays, today), workDays, today) }
      .filter(_.missingDays.nonEmpty)

  /** The one task of a scope, whoever it is assigned to and whatever its status, if it misses a day up to `until`. */
  def buildFor(tasks: Seq[FindTaskRespFull], scope: SlackerScope, workDays: Set[DayOfWeek]): Seq[TeamDailyTaskPlan] =
    tasks
      .find(_.id == scope.taskId)
      .map(taskPlan(_, workDays, scope.until))
      .filter(_.missingDays.nonEmpty)
      .toSeq

  private def withUpcomingDays(task: TeamDailyTaskPlan, workDays: Set[DayOfWeek], today: LocalDate) =
    task.copy(upcomingDays = TeamDailyPlan.upcomingDays(task, today, workDays))

  private def taskPlan(task: FindTaskRespFull, workDays: Set[DayOfWeek], today: LocalDate): TeamDailyTaskPlan =
    TeamDailyTaskPlan(
      taskId = task.id,
      name = task.name,
      statusName = task.taskStatus.name,
      statusEmoji = task.taskStatus.emoji,
      missingDays = SlackerMissingDays.of(
        task.logEntries.map(e => e.logDate),
        task.startDate,
        today,
        workDays
      ),
      previousStatus =
        task.logEntries.maxByOption(_.createdAt).fold[LogEntryStatus](LogEntryStatus.InProgress)(_.status),
      priority = task.priority,
      milestoneId = task.milestone,
      milestoneStepId = task.milestoneStepId,
      labels = task.taskLabels,
      startDate = task.startDate,
      dueDate = task.dueDate,
      endDate = task.endDate,
      logEntries = task.logEntries,
      description = task.description
    )

  def taskIds(candidates: Seq[TeamDailyTaskPlan]): Set[UUID] = candidates.map(_.taskId).toSet

  /** The tasks that were chosen; `None` means all of them. */
  def chosen(candidates: Seq[TeamDailyTaskPlan], selected: Option[Set[UUID]]): Seq[TeamDailyTaskPlan] =
    candidates.filter(task => selected.forall(_.contains(task.taskId)))

  def daysOf(task: TeamDailyTaskPlan, pastFirst: Set[UUID]): Seq[LocalDate] =
    SlackerDirection.of(pastFirst.contains(task.taskId)).order(task.missingDays)

  /** Every place Next walks through: choosing tasks, each day of each task in its direction, then the review. */
  def positions(plan: Seq[TeamDailyTaskPlan], pastFirst: Set[UUID]): Seq[SlackerPosition] =
    SlackerPosition.ChooseTasks +: plan.flatMap(task =>
      daysOf(task, pastFirst).map(SlackerPosition.Fill(task.taskId, _))
    ) :+ SlackerPosition.Review

  /** The days of a task to review and save: the days still to log and the upcoming days that were given a draft, oldest
    * first.
    */
  def daysToSave(task: TeamDailyTaskPlan, entries: Map[SlackerEntryKey, TeamDailyEntryDraft]): Seq[LocalDate] =
    (task.missingDays ++ task.upcomingDays.filter(day => entries.contains(SlackerEntryKey(task.taskId, day))))
      .sortBy(_.toEpochDay)

  /** The days a draft can be copied to from `current`: the days of the task still to log that have no draft, in the
    * order they are walked, then the upcoming days without one.
    */
  def selectableDays(
    task: TeamDailyTaskPlan,
    pastFirst: Set[UUID],
    entries: Map[SlackerEntryKey, TeamDailyEntryDraft],
    current: LocalDate
  ): List[LocalDate] =
    (daysOf(task, pastFirst) ++ task.upcomingDays)
      .filter(day => day != current && !entries.contains(SlackerEntryKey(task.taskId, day)))
      .toList

  /** Copies the draft of `from` onto each of `days` that is a day of the task still to log or an upcoming one and has
    * no draft yet: what was filled in is never overwritten. Without a draft at `from` nothing is copied.
    */
  def applyTo(
    entries: Map[SlackerEntryKey, TeamDailyEntryDraft],
    task: TeamDailyTaskPlan,
    from: SlackerEntryKey,
    days: Set[LocalDate]
  ): Map[SlackerEntryKey, TeamDailyEntryDraft] =
    entries.get(from).fold(entries) { source =>
      days
        .filter(day => day != from.date && (task.missingDays.contains(day) || task.upcomingDays.contains(day)))
        .map(SlackerEntryKey(task.taskId, _))
        .filterNot(entries.contains)
        .foldLeft(entries)((copied, key) => copied.updated(key, source))
    }

  /** A day starts as the day walked just before it, or as the last status of the task for the first one. */
  def defaultEntry(
    task: TeamDailyTaskPlan,
    pastFirst: Set[UUID],
    date: LocalDate,
    entries: Map[SlackerEntryKey, TeamDailyEntryDraft]
  ): TeamDailyEntryDraft = {
    val days = daysOf(task, pastFirst)
    val index = days.indexOf(date)
    val before = Option.when(index > 0)(days(index - 1))
    val status = before
      .flatMap(day => entries.get(SlackerEntryKey(task.taskId, day)))
      .fold(task.previousStatus)(_.status)
    TeamDailyEntryDraft(status, "")
  }
}
