package com.readmaxing.core.api

open class EdgeApiException(
    val statusCode: Int?,
    override val message: String,
    val url: String,
    cause: Throwable? = null,
) : Exception(message, cause)

class EdgeAuthException(
    statusCode: Int,
    message: String,
    url: String,
) : EdgeApiException(statusCode = statusCode, message = message, url = url)

class EdgeConfigException(
    override val message: String,
) : IllegalStateException(message)
