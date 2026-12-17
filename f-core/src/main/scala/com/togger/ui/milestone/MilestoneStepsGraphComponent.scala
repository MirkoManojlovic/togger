package com.togger.ui.milestone

import com.raquo.laminar.api.L._
import com.togger.dto.FindMilestoneStepResp
import com.togger.ui.components.ChartColorBadgeColor
import com.togger.ui.components.TgBadge
import com.togger.ui.components.TgProgressComponent
import com.togger.ui.components.TgProgressSize
import com.togger.ui.components.TgProgressStyles
import com.togger.ui.milestonetemplate.MilestoneStageEditing
import com.togger.ui.milestonetemplate.MilestoneStageEditing.Stages
import com.togger.ui.task.DateEmoji
import com.togger.ui.task.TgDateFormater
import org.scalajs.dom

import java.time.LocalDate
import java.util.UUID

/** What the graph can change when it is editable: `onLayoutChange` gets the new stages of step ids (the steps of a
  * stage run in parallel) and `onAdd(parallel)` asks for a new step, after the last stage or in parallel with it.
  * Keeping the layout and creating the step are up to the caller.
  */
case class MilestoneStepsGraphEditing(onLayoutChange: Stages[UUID] => Unit, onAdd: Boolean => Unit)

/** The steps of a milestone as a graph of progress bars: the stages side by side in sequence and the steps of a stage,
  * which run in parallel, stacked in one column. With `editing` a step can be dragged onto another stage to run in
  * parallel with it, or into the gap between stages to get a stage of its own, and steps can be added; without it the
  * graph is read only. Callers pass only the steps to show (no default step). With `onOpenStep` the name of a step is a
  * link that opens it.
  */
class MilestoneStepsGraphComponent(
  steps: Signal[Seq[FindMilestoneStepResp]],
  editing: Option[MilestoneStepsGraphEditing] = None,
  onOpenStep: Option[UUID => Unit] = None
) {

  /** Where a dragged step would land: in the stage, or in a stage of its own in the gap before a stage (the number of
    * stages is the gap after the last).
    */
  private sealed trait DropTarget
  private case class IntoStage(stage: Int) extends DropTarget
  private case class IntoGap(insertion: Int) extends DropTarget

  private val tgDateFormater = new TgDateFormater

  private val dragged = Var(Option.empty[UUID])
  private val dropTarget = Var(Option.empty[DropTarget])

  private val stagesSignal: Signal[Stages[FindMilestoneStepResp]] =
    steps.map(
      _.groupBy(_.position).toList.sortBy { case (position, _) => position }.map { case (_, stage) => stage.toList }
    )

  private def clearDrag(): Unit = {
    dragged.set(None)
    dropTarget.set(None)
  }

  private def idStages(stages: Stages[FindMilestoneStepResp]): Stages[UUID] = stages.map(_.map(_.id))

  private def drop(stages: Stages[FindMilestoneStepResp]): Unit = {
    val ids = idStages(stages)
    for {
      change <- editing
      step <- dragged.now()
      target <- dropTarget.now()
    } {
      val edited = target match {
        case IntoStage(stage)   => MilestoneStageEditing.joinStage(ids, step, stage)
        case IntoGap(insertion) => MilestoneStageEditing.moveToNewStage(ids, step, insertion)
      }
      if (edited != ids) change.onLayoutChange(edited)
    }
    clearDrag()
  }

  private def dragModifiers(step: FindMilestoneStepResp): Seq[Modifier[HtmlElement]] =
    Seq(
      draggable(true),
      cls("cursor-grab"),
      onDragStart --> { event =>
        event.dataTransfer.setData("text/plain", step.id.toString)
        event.dataTransfer.effectAllowed = dom.DataTransferEffectAllowedKind.move
        dragged.set(Some(step.id))
      },
      onDragEnd --> (_ => clearDrag()),
      cls <-- dragged.signal.map(id => if (id.contains(step.id)) "opacity-50" else "")
    )

  private def stepName(step: FindMilestoneStepResp): HtmlElement = {
    val name = div(cls("max-w-full self-start line-clamp-2 break-words text-sm font-semibold text-heading"), step.name)
    onOpenStep.fold(name) { open =>
      name.amend(
        cls("cursor-pointer hover:text-brand hover:underline"),
        onClick.mapToUnit --> (_ => open(step.id))
      )
    }
  }

  private def date(emoji: String, day: LocalDate, hover: String): HtmlElement =
    span(cls("whitespace-nowrap"), title(hover), s"$emoji ${tgDateFormater.asAmericanDate(day)}")

  /** Start and due date of the step, and its end date once it has one, a row each. Without an end date its row is kept,
    * unseen, so the cards are equally tall.
    */
  private def stepDates(step: FindMilestoneStepResp): HtmlElement =
    div(
      cls("flex flex-col gap-1 text-[11px] leading-4 text-body"),
      date(DateEmoji.Start, step.startDate, tgDateFormater.asStartDate(step.startDate)),
      date(DateEmoji.Due, step.dueDate, tgDateFormater.asDueDate(step.dueDate)),
      step.endDate.fold(date(DateEmoji.End, step.dueDate, "").amend(cls("invisible"), aria.hidden(true)))(end =>
        date(DateEmoji.End, end, tgDateFormater.asEndDate(end))
      )
    )

  private def stepBar(step: FindMilestoneStepResp): HtmlElement = {
    val bar = StepBar.of(step)
    val percent = TgProgressStyles.percent(bar.value, bar.max)
    div(
      cls("min-w-0 rounded-base border border-default bg-neutral-primary-soft p-2.5 shadow-md"),
      title := bar.title,
      editing.fold[Modifier[HtmlElement]](emptyMod)(_ => dragModifiers(step)),
      // The badge has its own row so the name gets the full width.
      div(
        cls("mb-1.5"),
        TgBadge(
          text = step.status.toStringWithEmoji,
          color = ChartColorBadgeColor.of(step.status),
          bordered = true
        ).element
          .amend(cls("whitespace-nowrap text-[10px]!"))
      ),
      div(
        cls("mb-1 flex flex-col gap-2"),
        stepName(step),
        stepDates(step)
      ),
      div(
        cls("mb-1 flex justify-end text-xs text-body"),
        span(s"${step.tasksDone} / ${step.tasksTotal} tasks ($percent%)")
      ),
      TgProgressComponent(value = bar.value, max = bar.max, color = bar.color, size = TgProgressSize.Small).element
    )
  }

  private def hovering(target: DropTarget): Signal[Boolean] =
    dragged.signal.combineWith(dropTarget.signal).map { case (drag, over) => drag.isDefined && over.contains(target) }

  /** A stage with several steps gets a tinted box to make the parallel run obvious. While dragging, every stage takes a
    * drop that makes the step run in parallel with it.
    */
  private def stageColumn(
    stage: Int,
    inStage: List[FindMilestoneStepResp],
    stages: Stages[FindMilestoneStepResp]
  ): HtmlElement =
    div(
      // the minimum width keeps a card readable; the graph scrolls sideways when the stages need more
      cls("flex min-w-0 flex-1 flex-col gap-2 p-1.5 sm:min-w-40"),
      if (inStage.size > 1) cls("rounded-base border border-default-medium bg-neutral-secondary-soft shadow-md")
      else cls("border border-transparent"),
      editing.fold[Modifier[HtmlElement]](emptyMod) { _ =>
        Seq[Modifier[HtmlElement]](
          onDragOver.preventDefault --> (_ => if (dragged.now().isDefined) dropTarget.set(Some(IntoStage(stage)))),
          onDrop.preventDefault --> (_ => drop(stages)),
          cls("rounded-base ring-2 ring-blue-500") <-- hovering(IntoStage(stage))
        )
      },
      inStage.map(stepBar)
    )

  /** The drop zone between two stages; a step dropped here, from a parallel stage or another one, gets a stage of its
    * own and so runs in sequence. It keeps its size while dragging so that the stages don't move under the pointer.
    */
  private def gap(insertion: Int, stages: Stages[FindMilestoneStepResp]): HtmlElement = {
    val dragging = dragged.signal.map(_.isDefined)
    div(
      cls(
        "flex h-6 w-full shrink-0 items-center justify-center rounded-base border border-transparent sm:h-auto sm:w-8"
      ),
      title := "Drop here to run the step in sequence",
      onDragOver.preventDefault --> (_ => if (dragged.now().isDefined) dropTarget.set(Some(IntoGap(insertion)))),
      onDrop.preventDefault --> (_ => drop(stages)),
      cls("border-dashed border-blue-500 text-blue-500") <-- dragging,
      cls("bg-blue-500 text-white") <-- hovering(IntoGap(insertion)),
      child.text <-- dragging.map(if (_) "↓" else ""),
      cls("sm:-rotate-90") <-- dragging
    )
  }

  private def graph(stages: Stages[FindMilestoneStepResp]): HtmlElement = {
    val columns = stages.zipWithIndex.map { case (inStage, stage) => stageColumn(stage, inStage, stages) }
    div(
      // the padding keeps the shadows and drop rings from being clipped by the scroll box
      cls("flex flex-col sm:flex-row sm:overflow-x-auto p-1 pb-2"),
      if (editing.isEmpty) cls("gap-2")
      else cls("gap-0"),
      if (editing.isEmpty) columns
      else
        columns.zipWithIndex.flatMap { case (column, index) => List(gap(index, stages), column) } :+
          gap(stages.size, stages)
    )
  }

  private def addButton(label: String, tip: String, parallel: Boolean, onAdd: Boolean => Unit): HtmlElement =
    button(
      typ("button"),
      cls(
        "px-3 py-1.5 text-sm font-medium text-heading bg-neutral-secondary-medium border border-default-medium rounded-base hover:bg-neutral-tertiary-medium"
      ),
      title := tip,
      label,
      onClick.mapToUnit --> (_ => onAdd(parallel))
    )

  private val addButtons: Modifier[HtmlElement] =
    editing.fold[Modifier[HtmlElement]](emptyMod) { change =>
      div(
        cls("flex flex-wrap items-center gap-2 mb-3"),
        addButton("+ Sequential step", "Add a step after the last stage", parallel = false, change.onAdd),
        addButton(
          "+ Parallel step",
          "Add a step that runs in parallel with the last stage",
          parallel = true,
          change.onAdd
        ),
        span(
          cls("text-sm text-body"),
          "Drag a step onto a stage to run in parallel with it, or between stages to run in sequence."
        )
      )
    }

  val element: HtmlElement =
    div(
      cls("mb-4"),
      addButtons,
      child <-- stagesSignal.map(stages =>
        if (stages.isEmpty) editing.fold[HtmlElement](div())(_ => div(cls("text-sm text-body"), "No steps yet."))
        else graph(stages)
      )
    )
}
