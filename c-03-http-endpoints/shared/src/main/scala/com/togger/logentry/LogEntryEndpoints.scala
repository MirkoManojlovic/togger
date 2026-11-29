package com.togger.logentry

import com.togger.auth.SecuredEndpoint
import com.togger.common.PageRequest
import com.togger.common.PaginatedResponse
import com.togger.common.PaginationInputs.pageQuery
import com.togger.common.TgEndpoints.TgSecuredEndpoint
import com.togger.common.TgEndpoints.TgSecuredEndpointEmptyBody
import com.togger.common.TgJsonSuccess
import com.togger.common.TgJsonSuccess.TgEmptyBody
import com.togger.dto.CreateLogEntriesBulkReq
import com.togger.dto.CreateLogEntriesBulkResp
import com.togger.dto.LogEntryDto
import com.togger.dto.LogEntryFilter
import com.togger.dto.LogEntryVersionDto
import io.circe.generic.auto._
import sttp.tapir._
import sttp.tapir.generic.auto._
import sttp.tapir.json.circe.jsonBody

import java.time.LocalDate
import java.util.UUID

class LogEntryEndpoints(securedEndpoint: SecuredEndpoint) {

  private val basePath: EndpointInput[Unit] = "log-entry"

  val saveEndpoint: TgSecuredEndpoint[LogEntryDto, LogEntryDto] =
    securedEndpoint.endpoint.post
      .in(basePath)
      .in(jsonBody[LogEntryDto])
      .out(jsonBody[TgJsonSuccess[LogEntryDto]])

  val saveBulkEndpoint: TgSecuredEndpoint[CreateLogEntriesBulkReq, CreateLogEntriesBulkResp] =
    securedEndpoint.endpoint.post
      .in(basePath / "bulk")
      .in(jsonBody[CreateLogEntriesBulkReq])
      .out(jsonBody[TgJsonSuccess[CreateLogEntriesBulkResp]])

  val findByTaskId: TgSecuredEndpoint[(UUID, PageRequest), PaginatedResponse[LogEntryDto]] =
    securedEndpoint.endpoint.get
      .in(basePath / path[UUID]("task-id"))
      .in(pageQuery)
      .out(jsonBody[TgJsonSuccess[PaginatedResponse[LogEntryDto]]])
  //      .tag(topic)
  //      .name(createName(findById))
  //      .summary(createSummary(findById))
  //      .description(s"Find $topic using id")

  private val logEntryFilterQuery: EndpointInput[LogEntryFilter] =
    query[Option[LocalDate]]("from")
      .and(query[Option[LocalDate]]("to"))
      .map { case (from, to) => LogEntryFilter(from, to) }(filter => (filter.from, filter.to))

  val findByProjectIdEndpoint: TgSecuredEndpoint[
    (UUID, LogEntryFilter, PageRequest),
    PaginatedResponse[LogEntryDto]
  ] =
    securedEndpoint.endpoint.get
      .in(basePath / "project" / path[UUID]("id"))
      .in(logEntryFilterQuery)
      .in(pageQuery)
      .out(jsonBody[TgJsonSuccess[PaginatedResponse[LogEntryDto]]])

  val updateEndpoint: TgSecuredEndpoint[LogEntryDto, LogEntryDto] =
    securedEndpoint.endpoint.put
      .in(basePath)
      .in(jsonBody[LogEntryDto])
      .out(jsonBody[TgJsonSuccess[LogEntryDto]])

  val listVersionsEndpoint: TgSecuredEndpoint[(UUID, PageRequest), PaginatedResponse[LogEntryVersionDto]] =
    securedEndpoint.endpoint.get
      .in(basePath / path[UUID]("id") / "version")
      .in(pageQuery)
      .out(jsonBody[TgJsonSuccess[PaginatedResponse[LogEntryVersionDto]]])

  val updateVersionEndpoint: TgSecuredEndpoint[LogEntryVersionDto, LogEntryVersionDto] =
    securedEndpoint.endpoint.put
      .in(basePath / "version")
      .in(jsonBody[LogEntryVersionDto])
      .out(jsonBody[TgJsonSuccess[LogEntryVersionDto]])

  val deleteEndpoint: TgSecuredEndpointEmptyBody[UUID] =
    securedEndpoint.endpoint.delete
      .in(basePath / path[UUID]("id"))
      .out(jsonBody[TgJsonSuccess[TgEmptyBody]])

  val deleteVersionEndpoint: TgSecuredEndpointEmptyBody[UUID] =
    securedEndpoint.endpoint.delete
      .in(basePath / "version" / path[UUID]("version"))
      .out(jsonBody[TgJsonSuccess[TgEmptyBody]])

}
