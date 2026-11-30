package com.togger.milestone

import com.togger.common.DbPageRequest
import com.togger.common.PaginatedResponse
import com.togger.dto.MilestoneFilter
import doobie.ConnectionIO

import java.util.UUID

case class MilestoneChildIds(steps: List[UUID], dates: List[UUID], summaries: List[UUID])

trait MilestoneRepo {

  def insert(milestone: Milestone): ConnectionIO[Milestone]
  def insertWithId(milestone: Milestone): ConnectionIO[Milestone]

  def findById(id: UUID): ConnectionIO[Milestone]

  def deleteById(id: UUID): ConnectionIO[Int]

  /** The ids of the steps, dates and summaries of the milestone, read before it is deleted for their tombstones. */
  def findChildIds(milestoneId: UUID): ConnectionIO[MilestoneChildIds]

  /** One page of the project's milestones whose latest version matches the filter, the one due first first. */
  def findPaginatedByProjectId(
    projectId: UUID,
    filter: MilestoneFilter,
    page: DbPageRequest
  ): ConnectionIO[PaginatedResponse[Milestone]]

}
