package com.example.runtime

class RuntimeFailure(
  val step: String,
  message: String,
  val hint: String? = null,
  cause: Throwable? = null,
) : Exception(message, cause)
