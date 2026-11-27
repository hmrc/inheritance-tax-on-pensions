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

package uk.gov.hmrc.inheritancetaxonpensions.models.etmp

import play.api.libs.json._

sealed trait NoticeSubmittedBy {
  def value: String
  def name: String
}

object NoticeSubmittedBy {
  case object PrOrPPR extends NoticeSubmittedBy {
    val value = "01"
    val name = "prOrPpr"
  }
  case object Beneficiary extends NoticeSubmittedBy {
    val value = "02"
    val name = "beneficiary"
  }

  // for backwards compatibility, it is boolean in user answers
  def apply(boolean: Boolean): NoticeSubmittedBy = if (boolean) PrOrPPR else Beneficiary

  def unapply(noticeSubmittedBy: NoticeSubmittedBy): Boolean = if (noticeSubmittedBy.value == "01") true else false

  implicit val writes: Writes[NoticeSubmittedBy] = noticeSubmittedBy => JsString(noticeSubmittedBy.value)
  implicit val reads: Reads[NoticeSubmittedBy] = Reads {
    case JsString(PrOrPPR.value) => JsSuccess(PrOrPPR)
    case JsString(Beneficiary.value) => JsSuccess(Beneficiary)
    case unknown => JsError(s"Unknown value for NoticeSubmittedBy: $unknown")
  }
}
