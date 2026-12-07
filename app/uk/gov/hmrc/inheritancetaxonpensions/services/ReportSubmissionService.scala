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

package uk.gov.hmrc.inheritancetaxonpensions.services

import uk.gov.hmrc.inheritancetaxonpensions.auth.IhtpAuthContext
import uk.gov.hmrc.http.HeaderCarrier
import uk.gov.hmrc.play.bootstrap.http.ErrorResponse
import uk.gov.hmrc.inheritancetaxonpensions.repositories.UserAnswersRepository
import uk.gov.hmrc.inheritancetaxonpensions.utils.UserAnswersHelper
import uk.gov.hmrc.inheritancetaxonpensions.models.etmp._
import uk.gov.hmrc.inheritancetaxonpensions.connectors.IhtpReportConnector
import uk.gov.hmrc.inheritancetaxonpensions.validators.{JSONSchemaValidator, SchemaPaths}
import uk.gov.hmrc.inheritancetaxonpensions.config.{AppConfig, Constants}
import com.google.inject.{Inject, Singleton}
import play.api.Logging
import play.api.libs.json._
import uk.gov.hmrc.inheritancetaxonpensions.models.audit.ReportSubmittedAuditModel
import uk.gov.hmrc.inheritancetaxonpensions.models._

import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try

import java.time.{Duration, Instant}
import java.util.concurrent.ConcurrentHashMap

@Singleton
class ReportSubmissionService @Inject() (
  userAnswersRepository: UserAnswersRepository,
  jsonPayloadSchemaValidator: JSONSchemaValidator,
  ihtpReportConnector: IhtpReportConnector,
  auditService: AuditService,
  amendmentService: AmendmentService,
  config: AppConfig
)(implicit ec: ExecutionContext)
    extends Logging {

  private val inProgressSubmissions =
    new ConcurrentHashMap[String, Future[Either[ErrorResponse, IhtpPaymentNoticeResponse]]]()

  def submitReport(
    userAnswersId: String,
    pstr: String,
    ihtpAuthContext: IhtpAuthContext[Any]
  )(implicit hc: HeaderCarrier): Future[Either[ErrorResponse, IhtpPaymentNoticeResponse]] =
    inProgressSubmissions.computeIfAbsent(
      userAnswersId,
      _ =>
        submitReportInternal(userAnswersId, pstr, ihtpAuthContext)
          .andThen { case _ =>
            inProgressSubmissions.remove(userAnswersId)
          }
    )

  def submitReportInternal(userAnswersId: String, pstr: String, ihtpAuthContext: IhtpAuthContext[Any])(implicit
    hc: HeaderCarrier
  ): Future[Either[ErrorResponse, IhtpPaymentNoticeResponse]] =
    for {
      userAnswersOpt <- userAnswersRepository.get(userAnswersId)
      result <- userAnswersOpt match {
        case Some(ua) if isSubmissionLocked(ua) =>
          logger.warn(
            s"[ReportSubmissionService][submitReport] User answer $userAnswersId is locked for submission within the last 5 minutes"
          )
          Future.successful(Left(ErrorCodes.duplicateSubmission))

        case Some(ua) =>
          val version = (ua.data \ Constants.ihtVersionPath).asOpt[String]
          val lockedUserAnswers =
            UserAnswersHelper
              .set(
                ua,
                JsPath \ "submissionLock",
                Instant.now().toString
              )
              .get

          for {
            _ <- userAnswersRepository.set(lockedUserAnswers)

            outcome <- amendmentService
              .applyChangeFlags(
                buildSubmissionPayload(lockedUserAnswers, pstr, ihtpAuthContext),
                pstr,
                lockedUserAnswers
              )
              .flatMap {
                case Left(errorResponse) =>
                  unlockSubmission(lockedUserAnswers).map(_ => Left(errorResponse))

                case Right(submissionPayload) =>
                  val payloadAsJson = Json.toJson(submissionPayload)
                  val schema = SchemaPaths.EPID1767_v1_2_0
                  val validationResult =
                    jsonPayloadSchemaValidator.validatePayload(schema, payloadAsJson)

                  if (validationResult.hasErrors) {
                    unlockSubmission(lockedUserAnswers).flatMap { _ =>
                      Future.failed(
                        SchemaValidationFailureException(
                          s"Invalid payload - validationErrors: ${validationResult.toString}"
                        )
                      )
                    }
                  } else {
                    ihtpReportConnector.submitReport(submissionPayload).flatMap {
                      case Right(submissionResponse) =>
                        auditService.audit(
                          ReportSubmittedAuditModel.build(submissionPayload, version)
                        )
                        Future.successful(Right(submissionResponse))

                      case Left(errorResponse) =>
                        unlockSubmission(lockedUserAnswers).map(_ => Left(errorResponse))
                    }
                  }
              }
          } yield outcome

        case None =>
          logger.warn(
            s"[ReportSubmissionService][submitReport] User answers not found for id: $userAnswersId"
          )
          Future.successful(Left(ErrorCodes.entityNotFound))
      }
    } yield result

  private def isSubmissionLocked(userAnswers: UserAnswers): Boolean =
    (userAnswers.data \ "submissionLock")
      .asOpt[String]
      .flatMap(value => Try(Instant.parse(value)).toOption)
      .exists { timestamp =>
        Duration.between(timestamp, Instant.now()).toMinutes < config.submissionLockDuration.toMinutes
      }

  private def unlockSubmission(userAnswers: UserAnswers): Future[Unit] = {
    val updatedUserAnswers =
      UserAnswersHelper.remove(userAnswers, JsPath \ "submissionLock").get

    userAnswersRepository.set(updatedUserAnswers).map(_ => ())
  }

  private def buildSubmissionPayload(
    userAnswers: UserAnswers,
    pstr: String,
    ihtpAuthContext: IhtpAuthContext[Any]
  ): IhtpPaymentNoticeSubmission = {
    val inheritanceTaxReferenceNumber =
      UserAnswersHelper.getMandatory(userAnswers, Constants.inheritanceTaxReferenceNumberPath)
    val deceasedTitle = UserAnswersHelper.getOptional(
      userAnswers,
      s"${Constants.nameOfDeceasedPath}.${Constants.deceasedTitle}"
    )
    val deceasedFirstForename = UserAnswersHelper.getMandatory(
      userAnswers,
      s"${Constants.nameOfDeceasedPath}.${Constants.deceasedFirstForename}"
    )
    val deceasedSecondForename = UserAnswersHelper.getOptional(
      userAnswers,
      s"${Constants.nameOfDeceasedPath}.${Constants.deceasedSecondForename}"
    )
    val deceasedSurname = UserAnswersHelper.getMandatory(
      userAnswers,
      s"${Constants.nameOfDeceasedPath}.${Constants.deceasedSurname}"
    )

    val hasNino = UserAnswersHelper.getMandatoryAs[Boolean](userAnswers, Constants.hasNinoPath)
    val (nino, reasonNoNino) =
      if (hasNino) {
        (Some(UserAnswersHelper.getMandatory(userAnswers, Constants.ninoPath)), None)
      } else {
        (None, Some(UserAnswersHelper.getMandatory(userAnswers, Constants.reasonNoNinoPath)))
      }

    val birthDeathDates = UserAnswersHelper.getMandatoryAs[BirthDeathDates](
      userAnswers,
      Constants.birthDeathDatesPath
    )

    val estateRepresentative = UserAnswersHelper.getMandatory(userAnswers, "estateRepresentative")

    val prDetails = buildPrDetails(userAnswers)

    val beneficiaryList = buildBeneficiaryList(userAnswers)
    val declarations = buildDeclarations(userAnswers, ihtpAuthContext)

    val reportDetails = ReportDetails(
      pstr = pstr,
      ihtPaymentReference = UserAnswersHelper.getOptionalAs[String](userAnswers, Constants.ihtPaymentReferencePath)
    )

    val deceased = Deceased(
      deceasedChangeFlag = None,
      deceasedPersonalDetails = DeceasedPersonalDetails(
        title = deceasedTitle,
        firstForename = deceasedFirstForename,
        secondForename = deceasedSecondForename,
        surname = deceasedSurname,
        ninoExist = YesNo(hasNino),
        nino = nino match {
          case Some(ni) => Some(ni)
          case _ => None
        },
        reasonNoNino = reasonNoNino match {
          case Some(reason) => Some(reason)
          case _ => None
        }
      ),
      deceasedDetails = DeceasedDetails(
        deceasedsDob = birthDeathDates.dateOfBirth,
        deceasedsDod = birthDeathDates.dateOfDeath,
        ihtRefNumber = inheritanceTaxReferenceNumber,
        noticeSubmittedBy = NoticeSubmittedBy(
          UserAnswersHelper.getMandatoryAs[Boolean](
            userAnswers,
            "didPrSubmit"
          )
        ),
        estateRepresentative = estateRepresentative
      )
    )

    IhtpPaymentNoticeSubmission(
      IhtNoticeRequest(
        reportDetails,
        deceased,
        prDetails,
        buildIhTaxInformation(userAnswers, beneficiaryList),
        beneficiaryList.map(Beneficiaries(_)),
        declarations
      )
    )
  }

  private def buildPrDetails(userAnswers: UserAnswers): PrDetails =
    val prType = UserAnswersHelper.getMandatory(userAnswers, "prType")
    val prContactDetails = prType match {
      case "organisation" =>
        val organisationDetails =
          UserAnswersHelper.getMandatoryAs[OrganisationDetails](userAnswers, "prDetails.organisation")
        PrContactDetails(
          orgName = Some(organisationDetails.info.organisationName),
          title = organisationDetails.info.title,
          firstForename = organisationDetails.info.firstForename,
          secondForename = organisationDetails.info.secondForename,
          surname = organisationDetails.info.surname,
          prAddress = organisationDetails.address
        )

      case "individual" =>
        val individualDetails = UserAnswersHelper.getMandatoryAs[IndividualDetails](
          userAnswers,
          "prDetails.individual"
        )
        PrContactDetails(
          title = individualDetails.name.title,
          firstForename = individualDetails.name.firstForename,
          secondForename = individualDetails.name.secondForename,
          surname = individualDetails.name.surname,
          prAddress = individualDetails.address
        )
    }

    PrDetails(None, IndividualOrOrg(prType), prContactDetails)

  private def buildIhTaxInformation(
    userAnswers: UserAnswers,
    beneficiaryList: Option[Seq[BeneficiaryDetails]]
  ): IhTaxInformation =
    IhTaxInformation(
      ihTaxChangeFlag = UserAnswersHelper.getOptionalAs[YesNo](userAnswers, "ihtTaxInformation.ihTaxChangeFlag"),
      dateNoticeReceived = UserAnswersHelper.getMandatory(
        userAnswers,
        "ihtTaxInformation.dateThePensionSchemeReceivedNoticeToPay"
      ),
      knownBeneficiaries = UserAnswersHelper
        .getOptionalAs[Boolean](
          userAnswers,
          "areBeneficiariesKnown"
        )
        .map(YesNo.apply),
      totalIhtPayable = totalOrBeneficiarySum(
        userAnswers,
        beneficiaryList,
        "ihtTaxInformation.totalIhtPayable",
        _.beneficiaryIhtPayable
      ),
      totalInterestPayable = totalOrBeneficiarySum(
        userAnswers,
        beneficiaryList,
        "ihtTaxInformation.totalInterestPayable",
        _.beneficiaryInterestPayable
      ),
      total = totalOrBeneficiarySum(
        userAnswers,
        beneficiaryList,
        "ihtTaxInformation.total",
        _.beneficiaryTotal
      )
    )

  private def totalOrBeneficiarySum(
    userAnswers: UserAnswers,
    beneficiaryList: Option[Seq[BeneficiaryDetails]],
    path: String,
    amount: BeneficiaryPaymentDetails => Double
  ): Option[Double] =
    beneficiaryList match {
      case Some(beneficiaries) => Some(beneficiaries.map(b => amount(b.beneficiaryPaymentDetails)).sum)
      case None => UserAnswersHelper.getOptionalAs[Double](userAnswers, path)
    }

  private def buildBeneficiaryList(userAnswers: UserAnswers): Option[Seq[BeneficiaryDetails]] = {
    val beneficiariesArray = userAnswers.data \ "beneficiaries"
    if (beneficiariesArray.isDefined) {
      Some(beneficiariesArray.as[Seq[JsObject]].flatMap { beneficiary =>
        val beneficiaryType = (beneficiary \ "beneficiaryType").as[String]
        beneficiaryType match {
          case "individual" =>
            val individualName = (beneficiary \ "beneficiaryDetails" \ "individual").as[IndividualName]
            val hasNino = (beneficiary \ "hasNino").as[Boolean]
            val (nino, reasonNoNino) =
              if (hasNino) {
                (Some((beneficiary \ "nino").as[String]), None)
              } else {
                (None, Some((beneficiary \ "reasonNoNino").as[String]))
              }
            Some(
              buildBeneficiaryDetails(
                beneficiaryType = beneficiaryType,
                beneficiaryTrustName = None,
                address = (beneficiary \ "beneficiaryAddress").as[AddressDetails],
                beneficiaryIhtPayable = (beneficiary \ "beneficiaryIhtPayable").as[Double],
                beneficiaryInterestPayable = (beneficiary \ "beneficiaryInterestPayable").as[Double],
                personalDetails = BeneficiaryPersonalDetails(
                  title = individualName.title,
                  firstForename = individualName.firstForename,
                  secondForename = individualName.secondForename,
                  surname = individualName.surname,
                  ninoExist = Some(YesNo(hasNino)),
                  nino = nino match {
                    case Some(ni) => Some(ni)
                    case _ => None
                  },
                  reasonNoNino = reasonNoNino match {
                    case Some(reason) => Some(reason)
                    case _ => None
                  }
                )
              )
            )
          case "trust" =>
            val trust = beneficiary \ "beneficiaryDetails" \ "trust"

            val beneficiaryTrustName =
              (trust \ "beneficiaryTrustName").as[String]

            val beneficiaryTrustContactName =
              (trust.as[JsObject] - "beneficiaryTrustName").as[IndividualName]

            Some(
              buildBeneficiaryDetails(
                beneficiaryType = beneficiaryType,
                beneficiaryTrustName = Some(beneficiaryTrustName),
                address = (beneficiary \ "beneficiaryAddress").as[AddressDetails],
                beneficiaryIhtPayable = (beneficiary \ "beneficiaryIhtPayable").as[Double],
                beneficiaryInterestPayable = (beneficiary \ "beneficiaryInterestPayable").as[Double],
                personalDetails = BeneficiaryPersonalDetails(
                  title = beneficiaryTrustContactName.title,
                  firstForename = beneficiaryTrustContactName.firstForename,
                  secondForename = beneficiaryTrustContactName.secondForename,
                  surname = beneficiaryTrustContactName.surname,
                  ninoExist = None,
                  nino = None,
                  reasonNoNino = None
                )
              )
            )
          case _ => None
        }
      })
    } else {
      None
    }
  }

  private def buildBeneficiaryDetails(
    beneficiaryType: String,
    beneficiaryTrustName: Option[String],
    address: AddressDetails,
    beneficiaryIhtPayable: Double,
    beneficiaryInterestPayable: Double,
    personalDetails: BeneficiaryPersonalDetails
  ): BeneficiaryDetails =
    BeneficiaryDetails(
      beneficiaryType = IndividualOrTrust(beneficiaryType),
      beneficiaryTrustName = beneficiaryTrustName,
      beneficiaryPersonalDetails = personalDetails,
      beneficiaryAddress = address,
      beneficiaryPaymentDetails = BeneficiaryPaymentDetails(
        beneficiaryIhtPayable = beneficiaryIhtPayable,
        beneficiaryInterestPayable = beneficiaryInterestPayable,
        beneficiaryTotal = beneficiaryIhtPayable + beneficiaryInterestPayable
      )
    )

  private def buildDeclarations(userAnswers: UserAnswers, ihtpAuthContext: IhtpAuthContext[Any]): Declarations =
    ihtpAuthContext.credentialRole match {
      case Constants.pspId =>
        Declarations(
          submittedBy = Constants.HEADER_VALUE_PSP,
          submitterId = ihtpAuthContext.psaPspId,
          psaDeclaration = None,
          pspDeclaration = Some(
            PspDeclaration(
              pspDeclaration1 = true,
              pspDeclaration2 = true,
              psaid = (userAnswers.data \ "declarations" \ "pspDeclaration" \ "psaId").as[String]
            )
          )
        )
      case _ =>
        Declarations(
          submittedBy = Constants.HEADER_VALUE_PSA,
          submitterId = ihtpAuthContext.psaPspId,
          psaDeclaration = Some(
            PsaDeclaration(
              psaDeclaration1 = true,
              psaDeclaration2 = true
            )
          ),
          pspDeclaration = None
        )
    }
}
