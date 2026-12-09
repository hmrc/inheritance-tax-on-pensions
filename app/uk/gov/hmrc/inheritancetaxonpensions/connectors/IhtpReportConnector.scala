/*
 * Copyright 2024 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package uk.gov.hmrc.inheritancetaxonpensions.connectors

import com.typesafe.config.Config
import uk.gov.hmrc.inheritancetaxonpensions.config.{AppConfig, Constants}
import uk.gov.hmrc.inheritancetaxonpensions.connectors.IhtpReportConnector.RetryableReportResponse
import uk.gov.hmrc.inheritancetaxonpensions.connectors.helpers.HIPHeaders
import org.apache.pekko.actor.ActorSystem
import models.{IhtpOverviewResponse, IhtpOverviewSuccess}
import uk.gov.hmrc.play.bootstrap.http.ErrorResponse
import uk.gov.hmrc.http.client.HttpClientV2
import uk.gov.hmrc.inheritancetaxonpensions.models._
import play.api.Logging
import play.api.libs.ws.JsonBodyWritables.writeableOf_JsValue
import play.api.libs.json.{JsValue, Json}
import play.api.http.Status._
import uk.gov.hmrc.http.{StringContextOps, _}

import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Failure, Success, Try}

import java.time.Instant
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import java.net.URLEncoder

class IhtpReportConnector @Inject() (
  headers: HIPHeaders,
  config: AppConfig,
  implicit val httpClient: HttpClientV2,
  override val configuration: Config,
  override val actorSystem: ActorSystem
)(implicit ec: ExecutionContext)
    extends HttpReadsInstances
    with Retries
    with Logging {

  def getOverview(
    pstr: String,
    dateFrom: String,
    dateTo: String,
    ihtPaymentReference: Option[String],
    ihtReference: Option[String],
    nino: Option[String]
  )(implicit hc: HeaderCarrier): Future[Either[ErrorResponse, IhtpOverviewResponse]] = {
    val url: String = overviewUrl(pstr, dateFrom, dateTo, ihtPaymentReference, ihtReference, nino)

    retryFor[Either[ErrorResponse, IhtpOverviewResponse]]("IHTP Report overview") {
      case UpstreamErrorResponse.WithStatusCode(status) if Constants.TransientErrorStatusCodes.contains(status) => true
    } {
      val startTime = Instant.now()
      httpClient
        .get(url"$url")
        .setHeader(headers.ihtpReportHeaders()*)
        .execute[HttpResponse]
        .map {
          case response if response.status == OK =>
            logger.info("[IhtpReportConnector][getOverview] IHTP Report overview retrieved successfully")
            Right(response.json.as[IhtpOverviewResponse])
          case response if response.status == BAD_REQUEST =>
            logger.warn("[IhtpReportConnector][getOverview] Bad request returned for overview")
            Left(ErrorCodes.badRequest)
          case response if response.status == UNAUTHORIZED =>
            logger.warn("[IhtpReportConnector][getOverview] Unauthorized returned for overview")
            Left(ErrorCodes.unauthorized)
          case response if response.status == NOT_FOUND =>
            logger.warn("[IhtpReportConnector][getOverview] Not found returned for overview")
            Left(ErrorCodes.entityNotFound)
          case response if response.status == UNPROCESSABLE_ENTITY && response.body.contains("\"code\":\"087\"") =>
            logger.info(
              "[IhtpReportConnector][getOverview] Unprocessable entity and body with code 087 returned for overview"
            )
            Right(IhtpOverviewResponse(IhtpOverviewSuccess(Seq())))
          case response if response.status == UNPROCESSABLE_ENTITY =>
            unprocessableEntity(response, "getOverview")
            Left(ErrorCodes.unprocessableEntity)
          case response if Constants.TransientErrorStatusCodes.contains(response.status) =>
            val elapsedTime = java.time.Duration.between(startTime, Instant.now()).toMillis
            logger.warn(
              s"[IhtpReportConnector][getOverview] IHTP Report overview failed with status: ${response.status}. This is a transient error the request will be retried, took: ${elapsedTime} milliseconds."
            )
            throw UpstreamErrorResponse(
              s"Transient error: ${response.status}",
              response.status,
              response.status
            )
          case response =>
            logger.warn(
              s"[IhtpReportConnector][getOverview] Unexpected status returned for overview: ${response.status}"
            )
            Left(ErrorCodes.unexpectedResponse)
        }
    }.recover {
      case UpstreamErrorResponse.WithStatusCode(statusCode)
          if Constants.TransientErrorStatusCodes.contains(statusCode) =>
        Left(ErrorCodes.unexpectedResponse)
    }
  }

  def getReport(
    pstr: String,
    fbNumber: Option[String],
    ihtPaymentReference: Option[String],
    versionNumber: Option[String]
  )(implicit hc: HeaderCarrier): Future[HttpResponse] = {
    val url: String = reportUrl(pstr, fbNumber, ihtPaymentReference, versionNumber)
    val reportHeaders = headers.ihtpReportHeaders()
    val correlationId = reportHeaders
      .collectFirst { case (name, value) if name.equalsIgnoreCase(correlationIdHeader) => value }
      .getOrElse(throw new IllegalStateException("HIP report headers must contain a correlation ID"))

    retryFor[HttpResponse]("IHTP Report retrieval") { case RetryableReportResponse(_) =>
      true
    } {
      val startTime = Instant.now()
      httpClient
        .get(url"$url")
        .setHeader(reportHeaders*)
        .execute[HttpResponse]
        .map {
          case response if Constants.TransientErrorStatusCodes.contains(response.status) =>
            val elapsedTime = java.time.Duration.between(startTime, Instant.now()).toMillis
            logger.warn(
              s"[IhtpReportConnector][getReport] IHTP Report retrieval failed with status: ${response.status} and took: ${elapsedTime} milliseconds."
            )
            throw RetryableReportResponse(response)
          case response =>
            normaliseReportResponse(response, correlationId)
        }
    }.recover { case RetryableReportResponse(response) =>
      normaliseReportResponse(response, correlationId)
    }
  }

  def submitReport(ihtpPaymentNoticeSubmission: IhtpPaymentNoticeSubmission)(implicit
    hc: HeaderCarrier
  ): Future[Either[ErrorResponse, IhtpPaymentNoticeResponse]] = {
    val url: String = config.submitReportUrl

    retryFor[Either[ErrorResponse, IhtpPaymentNoticeResponse]]("IHTP Report submission") {
      case UpstreamErrorResponse.WithStatusCode(status) if Constants.TransientErrorStatusCodes.contains(status) => true
    } {
      val startTime = Instant.now()
      httpClient
        .post(url"$url")
        .setHeader(headers.ihtpReportHeaders()*)
        .withBody(Json.toJson(ihtpPaymentNoticeSubmission))
        .execute[HttpResponse]
        .flatMap {
          case response if response.status == CREATED =>
            Try(response.json.as[IhtpPaymentNoticeResponse]) match {
              case Success(submissionResponse) =>
                logger.info(
                  "[IhtpReportConnector][submitReport] IHTP Report submitted successfully"
                )
                Future.successful(Right(submissionResponse))
              case Failure(_) =>
                logger.warn(
                  "[IhtpReportConnector][submitReport] Parsing failed for submission response"
                )
                Future.successful(Left(ErrorCodes.unexpectedResponse))
            }
          case response if response.status == BAD_REQUEST =>
            logger.warn(
              "[IhtpReportConnector][submitReport] Bad request returned for submission"
            )
            Future.successful(Left(ErrorCodes.badRequest))
          case response if response.status == UNAUTHORIZED =>
            logger.warn(
              "[IhtpReportConnector][submitReport] Unauthorized returned for submission"
            )
            Future.successful(Left(ErrorCodes.unauthorized))
          case response if response.status == NOT_FOUND =>
            logger.warn(
              "[IhtpReportConnector][submitReport] Not found returned for submission"
            )
            Future.successful(Left(ErrorCodes.entityNotFound))
          case response if response.status == UNPROCESSABLE_ENTITY =>
            if (response.body.contains("\"code\":\"004\"")) {
              logger.warn(
                "[IhtpReportConnector][submitReport] Unprocessable entity returned for submission due to a duplicate submission"
              )
              Future.successful(Left(ErrorCodes.duplicateSubmission))
            } else {
              unprocessableEntity(response, "submitReport")
              Future.successful(Left(ErrorCodes.unprocessableEntity))
            }
          case response if Constants.TransientErrorStatusCodes.contains(response.status) =>
            val elapsedTime = java.time.Duration.between(startTime, Instant.now()).toSeconds
            logger.warn(
              s"[IhtpReportConnector][submitReport] IHTP Report submission failed with status: ${response.status}. This is a transient error the request will be retried, took: ${elapsedTime} milliseconds."
            )
            throw UpstreamErrorResponse(
              s"Transient error: ${response.status}",
              response.status,
              response.status
            )
        }
    }.recover {
      case UpstreamErrorResponse.WithStatusCode(statusCode)
          if Constants.TransientErrorStatusCodes.contains(statusCode) =>
        Left(ErrorCodes.unexpectedResponse)
    }
  }

  private def normaliseReportResponse(response: HttpResponse, correlationId: String): HttpResponse =
    response.status match {
      case OK =>
        Try(response.json.as[IhtpPaymentNoticeRetrievalResponse]) match {
          case Success(_) =>
            logger.info("[IhtpReportConnector][getReport] IHTP Report retrieved successfully")
            withCorrelationId(response, correlationId)
          case Failure(error) =>
            logger.warn(
              s"[IhtpReportConnector][getReport] Invalid JSON returned for successful report retrieval"
            )
            unexpectedReportResponse(correlationId)
        }
      case status if documentedReportStatusCodes.contains(status) =>
        logger.warn(s"[IhtpReportConnector][getReport] Error status returned for report retrieval: $status")
        withCorrelationId(response, correlationId)
      case status if status == UNPROCESSABLE_ENTITY =>
        unprocessableEntity(response, "getReport")
        withCorrelationId(response, correlationId)
      case status =>
        logger.warn(s"[IhtpReportConnector][getReport] Unexpected status returned for report retrieval: $status")
        unexpectedReportResponse(correlationId)
    }

  private def withCorrelationId(response: HttpResponse, correlationId: String): HttpResponse =
    if (response.header(correlationIdHeader).isDefined) {
      response
    } else {
      HttpResponse(
        response.status,
        response.body,
        response.headers + (correlationIdHeader -> Seq(correlationId))
      )
    }

  private def unexpectedReportResponse(correlationId: String): HttpResponse =
    HttpResponse(
      INTERNAL_SERVER_ERROR,
      Json.obj(
        "origin" -> "HIP",
        "response" -> Json.arr(
          Json.obj(
            "type" -> "Unexpected response",
            "reason" -> "An unexpected response was received from the downstream service"
          )
        )
      ),
      Map(
        "Content-Type" -> Seq("application/json"),
        correlationIdHeader -> Seq(correlationId)
      )
    )

  private def overviewUrl(
    pstr: String,
    dateFrom: String,
    dateTo: String,
    ihtPaymentReference: Option[String],
    ihtReference: Option[String],
    nino: Option[String]
  ): String = {
    val queryParams =
      Seq(
        "pstr" -> pstr,
        "dateFrom" -> dateFrom,
        "dateTo" -> dateTo
      ) ++
        ihtPaymentReference.map("ihtPaymentReference" -> _).toSeq ++
        ihtReference.map("ihtReference" -> _).toSeq ++
        nino.map("nino" -> _).toSeq

    val queryString = queryParams
      .map { case (key, value) => s"$key=${URLEncoder.encode(value, StandardCharsets.UTF_8)}" }
      .mkString("&")

    s"${config.getOverviewUrl}?$queryString"
  }

  private def reportUrl(
    pstr: String,
    fbNumber: Option[String],
    ihtPaymentReference: Option[String],
    versionNumber: Option[String]
  ): String = {
    val queryParams = Seq(
      Some("pstr" -> pstr),
      fbNumber.map("fbNumber" -> _),
      ihtPaymentReference.map("ihtPaymentReference" -> _),
      versionNumber.map("versionNumber" -> _)
    ).flatten

    val queryString = queryParams
      .map { case (key, value) => s"$key=${URLEncoder.encode(value, StandardCharsets.UTF_8)}" }
      .mkString("&")

    s"${config.getReportUrl}?$queryString"
  }

  private def unprocessableEntity(response: HttpResponse, function: String) =
    Try(response.json.as[IhtpErrorsResponse]) match {
      case Success(errorsResponse) =>
        logger.warn(
          s"[IhtpReportConnector][${function}] Unprocessable entity returned with code: ${errorsResponse.errors.code
              .getOrElse("Unknown")}"
        )
      case Failure(_) =>
        logger.warn(
          s"[IhtpReportConnector][${function}] Unprocessable entity returned with invalid JSON"
        )
    }

  private val correlationIdHeader = "correlationid"
  private val documentedReportStatusCodes =
    Set(
      BAD_REQUEST,
      UNAUTHORIZED,
      FORBIDDEN,
      NOT_FOUND,
      UNSUPPORTED_MEDIA_TYPE,
      INTERNAL_SERVER_ERROR,
      SERVICE_UNAVAILABLE
    )
}

object IhtpReportConnector {
  final private case class RetryableReportResponse(response: HttpResponse)
      extends RuntimeException(s"Transient error: ${response.status}")
}
