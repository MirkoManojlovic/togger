package com.togger.ui.components

import com.raquo.laminar.api.L.Var
import com.togger.logentry.LogEntryDays

import java.time.LocalDate

/** The days picked on a calendar. Only a day that is selectable can be added, at most `maxPicked` of them.
  *
  * @param anchor
  *   the first day of a range that still waits for its last day.
  */
case class DaySelection(
  picked: Set[LocalDate] = Set.empty,
  maxPicked: Int = LogEntryDays.MaxDays,
  anchor: Option[LocalDate] = None
) {

  /** A click on a day: toggles it, or while ranges are picked gives the next end of a range. */
  def click(day: LocalDate, range: Boolean, selectable: LocalDate => Boolean): DaySelection =
    if (range) clickRange(day, selectable) else toggle(day, selectable)

  /** The first click marks the start; the second adds every selectable day from the start to it, in either order, the
    * oldest first while there is room. A day that is not selectable can be neither end. Without a start, a click on a
    * picked day removes it instead; with one, a picked day ends the range like any other.
    */
  def clickRange(day: LocalDate, selectable: LocalDate => Boolean): DaySelection =
    if (anchor.isEmpty && picked.contains(day)) copy(picked = picked - day)
    else if (!selectable(day)) this
    else anchor.fold(copy(anchor = Some(day)))(addRange(_, day, selectable))

  private def addRange(from: LocalDate, to: LocalDate, selectable: LocalDate => Boolean): DaySelection = {
    val (first, last) = if (from.isAfter(to)) (to, from) else (from, to)
    val added = Iterator
      .iterate(first)(_.plusDays(1))
      .takeWhile(!_.isAfter(last))
      .filter(day => selectable(day) && !picked.contains(day))
      .take(maxPicked - picked.size)
    copy(picked = picked ++ added, anchor = None)
  }

  def dropAnchor: DaySelection = copy(anchor = None)

  /** Removes a picked day, or adds a selectable one while there is room. */
  def toggle(day: LocalDate, selectable: LocalDate => Boolean): DaySelection =
    if (picked.contains(day)) copy(picked = picked - day)
    else if (selectable(day) && picked.size < maxPicked) copy(picked = picked + day)
    else this

  /** Exactly these days (those that are selectable, up to the maximum), as a quick pick does. */
  def replaceWith(days: Iterable[LocalDate], selectable: LocalDate => Boolean): DaySelection =
    copy(picked = days.filter(selectable).take(maxPicked).toSet, anchor = None)

  /** Drops the picked days that stopped being selectable. */
  def keeping(selectable: LocalDate => Boolean): DaySelection = copy(picked = picked.filter(selectable))

  def clear: DaySelection = copy(picked = Set.empty, anchor = None)

  def isEmpty: Boolean = picked.isEmpty
}

/** A quick pick: a label and the days it selects, oldest first. */
case class DayChip(label: String, days: List[LocalDate])

object DaySelectionChips {

  val NextCount: Int = 5

  /** The quick picks for the selectable days (in the order the screen walks them) around `current`: the rest of its
    * week, the next few days and all of them, then `extra` ones. A pick without days, or with the same days as an
    * earlier one, is left out.
    */
  def of(current: LocalDate, selectableInOrder: Seq[LocalDate], extra: List[DayChip] = Nil): List[DayChip] = {
    val week = weekStart(current)
    val all = selectableInOrder.toList
    val chips = List(
      DayChip("Rest of this week", all.filter(weekStart(_) == week)),
      DayChip(s"Next $NextCount days", all.take(NextCount)),
      DayChip("All remaining days", all)
    ) ++ extra
    chips.foldLeft(List.empty[DayChip]) { (kept, chip) =>
      if (chip.days.isEmpty || kept.exists(_.days.toSet == chip.days.toSet)) kept else kept :+ chip
    }
  }

  private def weekStart(day: LocalDate): LocalDate = day.minusDays((day.getDayOfWeek.getValue - 1).toLong)
}

/** A calendar's select mode: whether it is on, whether a click picks a day or the end of a range, the days picked and
  * which days can be picked (read at click time).
  */
case class DaySelectionState(
  modeVar: Var[Boolean] = Var(false),
  selectionVar: Var[DaySelection] = Var(DaySelection()),
  selectable: () => LocalDate => Boolean,
  rangeVar: Var[Boolean] = Var(false)
) {

  def click(day: LocalDate): Unit = {
    val allowed = selectable()
    selectionVar.update(_.click(day, rangeVar.now(), allowed))
  }

  def setRange(range: Boolean): Unit = {
    rangeVar.set(range)
    selectionVar.update(_.dropAnchor)
  }

  def turnOff(): Unit = {
    modeVar.set(false)
    rangeVar.set(false)
    selectionVar.update(_.clear)
  }
}
