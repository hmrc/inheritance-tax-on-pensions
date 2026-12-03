/*
 * Copyright 2026 HM Revenue & Customs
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

package uk.gov.hmrc.inheritancetaxonpensions.models

import org.scalatest.matchers.must.Matchers
import play.api.libs.json._
import models.{IhtpOverviewReport, IhtpOverviewResponse, IhtpOverviewSuccess}
import uk.gov.hmrc.inheritancetaxonpensions.config.Constants.dueDateDifferenceInDays
import utils.TestValues
import org.scalatest.freespec.AnyFreeSpec

import java.time.{Instant, LocalDate}

class IhtpOverviewResponseSpec extends AnyFreeSpec with Matchers with TestValues {

  private val submissionDate = Instant.parse("2026-04-10T16:12:49Z")
  private val dateNoticeReceived = LocalDate.of(2026, 2, 2)
  private val paymentDueDate = dateNoticeReceived.plusDays(dueDateDifferenceInDays)
  private val allocatedDate = LocalDate.of(2027, 10, 31)

  private val report = IhtpOverviewReport(
    uuid = None,
    fbNumber = Some(testFormBundleNumber),
    submissionDate = Some(submissionDate),
    dateNoticeReceived = Some(dateNoticeReceived),
    paymentDueDate = Some(paymentDueDate),
    ihtVersion = "001",
    inheritanceTaxReference = testIhtReference,
    ihtPaymentReference = Some(testIhtPaymentReference),
    firstForename = Some("Firstname"),
    surname = Some("Surname"),
    nino = Some(testNino),
    ihtStatus = "Submitted",
    allocatedDate = Some(allocatedDate)
  )

  private val ihtNoticeOverviewResponse = IhtpOverviewSuccess(
    ihtNoticeDetails = Seq(report)
  )

  private val response = IhtpOverviewResponse(ihtNoticeOverviewResponse)

  "IhtpOverviewResponse" - {

    "must successfully read from json" in {
      val json = Json.obj(
        "ihtNoticeOverviewResponse" -> Json.obj(
          "ihtNoticeDetails" -> Json.arr(
            Json.obj(
              "fbNumber" -> testFormBundleNumber,
              "submissionDate" -> "2026-04-10T16:12:49Z",
              "dateNoticeReceived" -> "2026-02-02",
              "paymentDueDate" -> "2026-03-09",
              "ihtVersion" -> "001",
              "inheritanceTaxReference" -> testIhtReference,
              "ihtPaymentReference" -> testIhtPaymentReference,
              "title" -> "Dr",
              "firstForename" -> "Firstname",
              "secondForename" -> "M",
              "surname" -> "Surname",
              "nino" -> testNino,
              "ihtStatus" -> "Submitted",
              "allocatedDate" -> "2027-10-31"
            )
          )
        )
      )

      json.validate[IhtpOverviewResponse] mustBe JsSuccess(response)
    }

    "must successfully write to json" in {
      val json = Json.toJson(response)

      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "fbNumber").as[String] mustBe testFormBundleNumber
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "submissionDate")
        .as[String] mustBe "2026-04-10T16:12:49Z"
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "dateNoticeReceived")
        .as[String] mustBe "2026-02-02"
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "paymentDueDate").as[String] mustBe "2026-03-09"
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "ihtVersion").as[String] mustBe "001"
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "inheritanceTaxReference")
        .as[String] mustBe testIhtReference
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "ihtPaymentReference")
        .as[String] mustBe testIhtPaymentReference
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "firstForename").as[String] mustBe "Firstname"
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "surname").as[String] mustBe "Surname"
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "nino").as[String] mustBe testNino
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "ihtStatus").as[String] mustBe "Submitted"
      (json \ "ihtNoticeOverviewResponse" \ "ihtNoticeDetails" \ 0 \ "allocatedDate").as[String] mustBe "2027-10-31"
    }

    "must fail to read when success is missing" in {
      Json.obj().validate[IhtpOverviewResponse] mustBe a[JsError]
    }

    "must fail to read when the json is not an object" in {
      JsString("not-an-object").validate[IhtpOverviewResponse] mustBe a[JsError]
    }

    "must expose its case class values" in {
      response.ihtNoticeOverviewResponse mustBe ihtNoticeOverviewResponse
      response.copy(ihtNoticeOverviewResponse = ihtNoticeOverviewResponse) mustBe response
      response.productElement(0) mustBe ihtNoticeOverviewResponse
      response.productArity mustBe 1
      response.productPrefix mustBe "IhtpOverviewResponse"
      response.toString must include("IhtpOverviewResponse")
    }
  }

  "IhtpOverviewSuccess" - {

    "must successfully read from json" in {
      val json = Json.obj(
        "ihtNoticeDetails" -> Json.arr(Json.toJson(report))
      )

      json.validate[IhtpOverviewSuccess] mustBe JsSuccess(ihtNoticeOverviewResponse)
    }

    "must successfully write to json" in {
      val json = Json.toJson(ihtNoticeOverviewResponse)

      (json \ "ihtNoticeDetails").as[Seq[IhtpOverviewReport]] mustBe Seq(report)
    }

    "must read and write an empty overview list" in {
      val success = IhtpOverviewSuccess(Seq.empty)
      val json = Json.toJson(success)

      json.validate[IhtpOverviewSuccess] mustBe JsSuccess(success)
      (json \ "ihtNoticeDetails").as[Seq[IhtpOverviewReport]] mustBe Seq.empty
    }

    "must fail to read when required fields are missing" in {
      Json.obj().validate[IhtpOverviewSuccess] mustBe a[JsError]
    }

    "must fail to read when the json is not an object" in {
      JsString("not-an-object").validate[IhtpOverviewSuccess] mustBe a[JsError]
    }

    "must expose its case class values" in {
      ihtNoticeOverviewResponse.ihtNoticeDetails mustBe Seq(report)
      ihtNoticeOverviewResponse.copy(ihtNoticeDetails = Seq(report)) mustBe ihtNoticeOverviewResponse
      ihtNoticeOverviewResponse.productElement(0) mustBe Seq(report)
      ihtNoticeOverviewResponse.productArity mustBe 1
      ihtNoticeOverviewResponse.productPrefix mustBe "IhtpOverviewSuccess"
      ihtNoticeOverviewResponse.toString must include("IhtpOverviewSuccess")
    }

    "must retain only the highest numerical version for each payment reference" in {
      val versionOne = report.copy(ihtVersion = "001")
      val versionTwo = report.copy(ihtVersion = "002", fbNumber = Some(secondFormBundleNumber))
      val otherReport = report.copy(
        ihtPaymentReference = Some(secondIhtPaymentReference),
        inheritanceTaxReference = secondIhtReference
      )

      val result = IhtpOverviewSuccess.filterForHighestVersion(
        List(versionOne, otherReport, versionTwo),
        Nil
      )

      result.ihtNoticeDetails must contain theSameElementsAs Seq(versionTwo, otherReport)
    }

    "must retain reports that do not have a payment reference" in {
      val firstDraft = report.copy(uuid = Some("first-draft"), ihtPaymentReference = None, ihtVersion = "000")
      val secondDraft = report.copy(uuid = Some("second-draft"), ihtPaymentReference = None, ihtVersion = "000")

      val result = IhtpOverviewSuccess.filterForHighestVersion(List(firstDraft, secondDraft), Nil)

      result.ihtNoticeDetails mustBe Seq(firstDraft, secondDraft)
    }
  }

  "IhtpOverviewReport" - {

    "must successfully read from json" in {
      val json = Json.obj(
        "fbNumber" -> testFormBundleNumber,
        "submissionDate" -> "2026-04-10T16:12:49Z",
        "dateNoticeReceived" -> "2026-02-02",
        "paymentDueDate" -> "2026-03-09",
        "ihtVersion" -> "001",
        "inheritanceTaxReference" -> testIhtReference,
        "ihtPaymentReference" -> testIhtPaymentReference,
        "title" -> "Dr",
        "firstForename" -> "Firstname",
        "secondForename" -> "M",
        "surname" -> "Surname",
        "nino" -> testNino,
        "ihtStatus" -> "Submitted",
        "allocatedDate" -> "2027-10-31"
      )

      json.validate[IhtpOverviewReport] mustBe JsSuccess(report)
    }

    "must successfully write to json" in {
      val json = Json.toJson(report)

      json.validate[IhtpOverviewReport] mustBe JsSuccess(report)
    }

    "must handle missing optional fields when reading from json" in {
      val json = Json.obj(
        "ihtVersion" -> "000",
        "ihtPaymentReference" -> secondIhtPaymentReference,
        "ihtStatus" -> "In progress"
      )

      json.validate[IhtpOverviewReport] mustBe JsSuccess(
        IhtpOverviewReport(
          uuid = None,
          fbNumber = None,
          submissionDate = None,
          dateNoticeReceived = None,
          paymentDueDate = None,
          ihtVersion = "000",
          inheritanceTaxReference = secondIhtReference,
          ihtPaymentReference = Some(secondIhtPaymentReference),
          firstForename = None,
          surname = None,
          nino = None,
          ihtStatus = "In progress",
          allocatedDate = None
        )
      )
    }

    "must use the full payment reference as the inheritance tax reference when it is shorter than 11 characters" in {
      val json = Json.obj(
        "ihtVersion" -> "001",
        "ihtPaymentReference" -> "SHORT",
        "ihtStatus" -> "Submitted"
      )

      json.as[IhtpOverviewReport].inheritanceTaxReference mustBe "SHORT"
    }

    "must default the inheritance tax reference to empty when there is no payment reference" in {
      val json = Json.obj(
        "ihtVersion" -> "000",
        "ihtStatus" -> "In progress"
      )

      json.as[IhtpOverviewReport].inheritanceTaxReference mustBe ""
    }

    "must write optional fields as null when they are not present" in {
      val report = this.report.copy(
        ihtPaymentReference = None,
        nino = None,
        allocatedDate = None
      )

      val json = Json.toJson(report)

      (json \ "ihtPaymentReference").asOpt[String] mustBe None
      (json \ "title").asOpt[String] mustBe None
      (json \ "secondForename").asOpt[String] mustBe None
      (json \ "nino").asOpt[String] mustBe None
      (json \ "allocatedDate").asOpt[String] mustBe None
    }

    "must fail to read when required fields are missing" in {
      Json
        .obj(
          "submissionDate" -> "2026-04-10T16:12:49Z",
          "dateNoticeReceived" -> "2026-02-02",
          "paymentDueDate" -> "2026-03-09",
          "inheritanceTaxReference" -> testIhtReference,
          "firstForename" -> "Firstname",
          "surname" -> "Surname",
          "ihtStatus" -> "Submitted"
        )
        .validate[IhtpOverviewReport] mustBe a[JsError]
    }

    "must fail to read when date fields have the wrong type" in {
      Json
        .obj(
          "fbNumber" -> testFormBundleNumber,
          "submissionDate" -> "not-a-date",
          "dateNoticeReceived" -> "not-a-date",
          "paymentDueDate" -> "not-a-date",
          "ihtVersion" -> "001",
          "inheritanceTaxReference" -> testIhtReference,
          "firstForename" -> "Firstname",
          "surname" -> "Surname",
          "ihtStatus" -> "Submitted"
        )
        .validate[IhtpOverviewReport] mustBe a[JsError]
    }

    "must expose all case class values" in {
      report.fbNumber mustBe Some(testFormBundleNumber)
      report.submissionDate mustBe Some(submissionDate)
      report.dateNoticeReceived mustBe Some(dateNoticeReceived)
      report.paymentDueDate mustBe Some(paymentDueDate)
      report.ihtVersion mustBe "001"
      report.inheritanceTaxReference mustBe testIhtReference
      report.ihtPaymentReference mustBe Some(testIhtPaymentReference)
      report.firstForename mustBe Some("Firstname")
      report.surname mustBe Some("Surname")
      report.nino mustBe Some(testNino)
      report.ihtStatus mustBe "Submitted"
      report.copy(
        fbNumber = report.fbNumber,
        submissionDate = report.submissionDate,
        dateNoticeReceived = report.dateNoticeReceived,
        paymentDueDate = report.paymentDueDate,
        ihtVersion = report.ihtVersion,
        inheritanceTaxReference = report.inheritanceTaxReference,
        ihtPaymentReference = report.ihtPaymentReference,
        firstForename = report.firstForename,
        surname = report.surname,
        nino = report.nino,
        ihtStatus = report.ihtStatus,
        allocatedDate = report.allocatedDate
      ) mustBe report
      report.productArity mustBe 13
      report.productPrefix mustBe "IhtpOverviewReport"
      (report.productIterator.toSeq must contain).allOf(
        Some(testFormBundleNumber),
        "001",
        Some("Firstname"),
        Some("Surname")
      )
      report.toString must include("IhtpOverviewReport")
    }

    "must format deceasedName" in {
      report.deceasedName mustBe "Firstname Surname"
    }
  }
}
