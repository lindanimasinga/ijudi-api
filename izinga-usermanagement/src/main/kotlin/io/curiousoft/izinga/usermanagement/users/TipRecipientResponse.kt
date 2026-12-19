package io.curiousoft.izinga.usermanagement.users

/**
 * SEC-TIP-01: Minimal public projection of a UserProfile for the anonymous tip flow.
 *
 * Contains ONLY the three fields that pay.izinga.co.za/tip consumes:
 *   id        — identifies the recipient when initiating the payment
 *   name      — displayed in the tip UI
 *   imageUrl  — displayed in the tip UI
 *
 * ALL other profile fields (mobileNumber, emailAddress, idNumber, bank, address,
 * documents, lat/long, role, verificationCode, badges, etc.) are intentionally absent.
 * This DTO is the ONLY response type allowed from the public /public/tip-recipient/{id}
 * endpoint — returning a full UserProfile or Profile from that endpoint is a PII leak.
 *
 * Do NOT add fields to this class without a security review against SEC-PII-01.
 */
data class TipRecipientResponse(
    val id: String,
    val name: String?,
    val imageUrl: String?
)
