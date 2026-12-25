package eu.kanade.tachiyomi.network

/** A response that wasn't successful. */
class HttpException(val code: Int) : IllegalStateException("HTTP error $code")
