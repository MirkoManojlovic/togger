package com.togger.ui.project

import com.raquo.laminar.api.L._
import com.togger.ui.localstorage.LocalStorage

import java.util.UUID
import scala.util.Try

/** The active milestones opened on the project home page, kept in localStorage; any other one is closed. */
class MilestoneExpandStore(localStorage: LocalStorage) {

  private val expandedVar: Var[Set[UUID]] = Var(read)

  def isExpanded(milestoneId: UUID): Signal[Boolean] = expandedVar.signal.map(_.contains(milestoneId)).distinct

  def toggle(milestoneId: UUID): Unit = {
    val current = expandedVar.now()
    val next = if (current.contains(milestoneId)) current - milestoneId else current + milestoneId
    expandedVar.set(next)
    localStorage.setItem(MilestoneExpandStore.StorageKey, next.mkString(","))
  }

  private def read: Set[UUID] =
    localStorage
      .getItem(MilestoneExpandStore.StorageKey)
      .toSet
      .flatMap((stored: String) => stored.split(",").flatMap(id => Try(UUID.fromString(id)).toOption))
}

object MilestoneExpandStore {
  val StorageKey = "tg-home-expanded-milestones"
}
