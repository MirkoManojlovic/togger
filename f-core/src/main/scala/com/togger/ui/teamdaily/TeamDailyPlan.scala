package com.togger.ui.teamdaily

import com.togger.dto.FindTaskLabelResp
import com.togger.dto.FindTaskRespFull
import com.togger.dto.LogEntryDto
import com.togger.dto.SearchAccountDto
import com.togger.logentry.LogEntryStatus
import com.togger.task.TaskPriority
import com.togger.ui.slacker.SlackerMissingDays

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID

case class TeamDailyTaskPlan(
  taskId: UUID,
  name: String,
  statusName: String,
  missingDays: Seq[LocalDate],
  previousStatus: LogEntryStatus,
  priority: TaskPriority,
  milestoneId: Option[UUID],
  labels: Seq[FindTaskLabelResp],
  startDate: LocalDate,
  dueDate: LocalDate,
  logEntries: Seq[LogEntryDto] = Seq.empty,
  description: String = "",
  statusEmoji: String = "",
  todayEntry: Option[LogEntryDto] = None,
  milestoneStepId: Option[UUID] = None,
  endDate: Option[LocalDate] = None,
  upcomingDays: Seq[LocalDate] = Seq.empty
) {

  def statusLabel: String = s"$statusEmoji $statusName".trim

  /** The newest log entry before today, shown while filling in today's so the user sees what was said last. */
  def latestEntry: Option[LogEntryDto] =
    logEntries.filterNot(entry => todayEntry.exists(_.id == entry.id)).maxByOption(_.createdAt)
}

case class TeamDailyMemberPlan(member: SearchAccountDto, tasks: Seq[TeamDailyTaskPlan])

sealed trait TeamDailyPosition
object TeamDailyPosition {
  case object ChooseMembers extends TeamDailyPosition
  case object ChooseTasks extends TeamDailyPosition
  case class Fill(memberId: UUID, taskId: UUID, date: LocalDate) extends TeamDailyPosition
  case object Review extends TeamDailyPosition
}

/** What the daily asks for each chosen member: their open tasks, in status order, with the days still to log. */
object TeamDailyPlan {

  def build(
    tasks: Seq[FindTaskRespFull],
    members: Seq[SearchAccountDto],
    selectedIds: Set[UUID],
    today: LocalDate
  ): Seq[TeamDailyMemberPlan] =
    members.filter(member => selectedIds.contains(member.id)).flatMap { member =>
      val memberTasks = tasks
        .filter(_.assignedTo.exists(_.id == member.id))
        .flatMap(task => TeamDailyStatusOrder.rank(task.taskStatus.name).map(rank => rank -> task))
        .sortBy { case (rank, task) => (rank, task.name) }
        .map { case (_, task) => taskPlan(task, today) }
      Option.when(memberTasks.nonEmpty)(TeamDailyMemberPlan(member, memberTasks))
    }

  private def taskPlan(task: FindTaskRespFull, today: LocalDate): TeamDailyTaskPlan = {
    val latest = task.logEntries.maxByOption(_.createdAt)
    TeamDailyTaskPlan(
      taskId = task.id,
      name = task.name,
      statusName = task.taskStatus.name,
      statusEmoji = task.taskStatus.emoji,
      missingDays = MissingLogDays.of(today),
      todayEntry = task.logEntries
        .filter(e => e.logDate == today)
        .maxByOption(_.createdAt),
      previousStatus = latest.fold[LogEntryStatus](LogEntryStatus.InProgress)(_.status),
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
  }

  /** How many work days ahead a draft can be copied to. */
  val MaxUpcomingDays: Int = 30

  /** The work days after `today` a draft can be copied to: up to the end date of the task (open-ended without one),
    * without a saved entry, the nearest `MaxUpcomingDays` of them.
    */
  def upcomingDays(task: TeamDailyTaskPlan, today: LocalDate, workDays: Set[DayOfWeek]): List[LocalDate] = {
    val logged = task.logEntries.map(_.logDate).toSet
    val limit = today.plusDays(MaxUpcomingDays.toLong * 7)
    if (workDays.isEmpty) Nil
    else
      Iterator
        .iterate(today.plusDays(1))(_.plusDays(1))
        .takeWhile(day => !day.isAfter(limit) && !task.endDate.exists(day.isAfter))
        .filter(day => workDays.contains(day.getDayOfWeek) && !logged.contains(day))
        .take(MaxUpcomingDays)
        .toList
  }

  /** The work days before `today` without a saved entry, from the start of the task up to its end date. */
  def pastDays(task: TeamDailyTaskPlan, today: LocalDate, workDays: Set[DayOfWeek]): List[LocalDate] = {
    val yesterday = today.minusDays(1)
    val until = task.endDate.filter(_.isBefore(yesterday)).getOrElse(yesterday)
    SlackerMissingDays.of(task.logEntries.map(_.logDate), task.startDate, until, workDays).toList
  }

  /** The missing past days and the upcoming days that have no draft yet, for `memberId`, oldest first: the days a draft
    * can be copied to.
    */
  def selectableDays(
    memberId: UUID,
    task: TeamDailyTaskPlan,
    today: LocalDate,
    workDays: Set[DayOfWeek],
    entries: Map[TeamDailyEntryKey, TeamDailyEntryDraft]
  ): List[LocalDate] =
    (pastDays(task, today, workDays) ++ upcomingDays(task, today, workDays)).filterNot(day =>
      entries.contains(TeamDailyEntryKey(memberId, task.taskId, day))
    )

  /** Copies the draft of `from` onto each of `days` that is `allowed` and has no draft yet: what was filled in is never
    * overwritten. Without a draft at `from` nothing is copied.
    */
  def applyTo(
    entries: Map[TeamDailyEntryKey, TeamDailyEntryDraft],
    from: TeamDailyEntryKey,
    days: Set[LocalDate],
    allowed: Set[LocalDate]
  ): Map[TeamDailyEntryKey, TeamDailyEntryDraft] =
    entries.get(from).fold(entries) { source =>
      days
        .filter(day => day != from.date && allowed.contains(day))
        .map(day => from.copy(date = day))
        .filterNot(entries.contains)
        .foldLeft(entries)((copied, key) => copied.updated(key, source))
    }

  /** The days of a task to review and save: the days it is asked about and the other days that were given a draft,
    * oldest first.
    */
  def daysOf(
    memberId: UUID,
    task: TeamDailyTaskPlan,
    entries: Map[TeamDailyEntryKey, TeamDailyEntryDraft]
  ): List[LocalDate] =
    (task.missingDays ++ entries.keys
      .filter(k => k.memberId == memberId && k.taskId == task.taskId)
      .map(_.date)).distinct
      .sortBy(_.toEpochDay)
      .toList

  def taskIds(candidates: Seq[TeamDailyMemberPlan]): Set[UUID] =
    candidates.flatMap(_.tasks.map(_.taskId)).toSet

  /** The tasks that were chosen; `None` means all of them. Members left without a task are dropped. */
  def chosen(candidates: Seq[TeamDailyMemberPlan], selected: Option[Set[UUID]]): Seq[TeamDailyMemberPlan] =
    candidates.flatMap { member =>
      val tasks = member.tasks.filter(task => selected.forall(_.contains(task.taskId)))
      Option.when(tasks.nonEmpty)(member.copy(tasks = tasks))
    }

  /** Every place Next walks through: choosing members, choosing tasks, each task of each member, then the review. */
  def positions(plan: Seq[TeamDailyMemberPlan]): Seq[TeamDailyPosition] =
    TeamDailyPosition.ChooseMembers +: TeamDailyPosition.ChooseTasks +: plan.flatMap { member =>
      member.tasks.flatMap { task =>
        task.missingDays.map(TeamDailyPosition.Fill(member.member.id, task.taskId, _))
      }
    } :+ TeamDailyPosition.Review
}
