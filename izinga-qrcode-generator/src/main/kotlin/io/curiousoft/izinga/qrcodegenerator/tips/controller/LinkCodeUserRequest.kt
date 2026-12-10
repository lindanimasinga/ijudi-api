package io.curiousoft.izinga.qrcodegenerator.tips.controller

import jakarta.validation.constraints.NotBlank

class LinkCodeUserRequest(
    @field:NotBlank val userId: String,
    @field:NotBlank val linkCode: String
)
