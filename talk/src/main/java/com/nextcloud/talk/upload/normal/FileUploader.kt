/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2022-2024 Marcel Hibbe <dev@mhibbe.de>
 * SPDX-FileCopyrightText: 2023 Andy Scherzinger <info@andy-scherzinger.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.upload.normal

import android.content.Context
import android.net.Uri
import android.util.Log
import com.nextcloud.talk.api.NcApi
import com.nextcloud.talk.api.NcApiCoroutines
import com.nextcloud.talk.application.NextcloudTalkApplication
import com.nextcloud.talk.dagger.modules.RestModule
import com.nextcloud.talk.data.user.model.User
import com.nextcloud.talk.utils.ApiUtils
import com.nextcloud.talk.utils.FileUtils
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.schedulers.Schedulers
import okhttp3.Request
import okio.BufferedSink
import okio.source
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody
import okhttp3.MediaType
import java.io.File
import java.io.IOException

class FileUploader(
    okHttpClient: OkHttpClient,
    val context: Context,
    val currentUser: User,
    val roomToken: String,
    val ncApi: NcApi,
    val file: File,
    val ncApiCoroutines: NcApiCoroutines
) {

    // M9: only the MKCOL client
    private var okHttpClientNoRedirects: OkHttpClient? = null
    private var okhttpClient: OkHttpClient = okHttpClient

    init {
        initHttpClient(okHttpClient, currentUser)
    }

    suspend fun uploadToConversationSubfolder(sourceFileUri: Uri, target: String): Boolean {
        val response = ncApiCoroutines.uploadFile(
            currentUser.getCredentials(),
            ApiUtils.getUrlForFileUpload(
                currentUser.baseUrl!!,
                currentUser.userId!!,
                target
            ),
            createRequestBody(sourceFileUri)
        )
        return response.isSuccessful
    }

    fun upload(sourceFileUri: Uri, fileName: String, remotePath: String, metaData: String?): Observable<Boolean> =
        ncApi.uploadFile(
            ApiUtils.getCredentials(
                currentUser.username,
                currentUser.token
            ),
            ApiUtils.getUrlForFileUpload(
                currentUser.baseUrl!!,
                currentUser.userId!!,
                remotePath
            ),
            createRequestBody(sourceFileUri)
        )
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .flatMap { response ->
                if (response.isSuccessful) {
                    FileUtils.copyFileToCache(context, sourceFileUri, fileName)
                    Observable.just(true)
                } else {
                    if (response.code() == HTTP_CODE_NOT_FOUND ||
                        response.code() == HTTP_CODE_CONFLICT
                    ) {
                        createDavResource(sourceFileUri, fileName, remotePath, metaData)
                    } else {
                        Observable.just(false)
                    }
                }
            }

    private fun createDavResource(
        sourceFileUri: Uri,
        fileName: String,
        remotePath: String,
        metaData: String?
    ): Observable<Boolean> =
        Observable.fromCallable {
            val userFileUploadPath = ApiUtils.userFileUploadPath(
                currentUser.baseUrl!!,
                currentUser.userId!!
            )
            val userTalkAttachmentsUploadPath = ApiUtils.userTalkAttachmentsUploadPath(
                currentUser.baseUrl!!,
                currentUser.userId!!
            )

            // M9: dav4jvm is not in :talk (R8 found 2.x classes missing); MKCOL by hand, 405 = exists.
            createFolder(userFileUploadPath)
            createFolder(userTalkAttachmentsUploadPath)
            true
        }
            .subscribeOn(Schedulers.io())
            .flatMap { upload(sourceFileUri, fileName, remotePath, metaData) }

    // M9: streams from the Uri instead of readBytes() (no whole file in memory; this replaces the chunked
    // upload, which needed dav4jvm). Ceiling: a failed big upload restarts from zero.
    private fun createRequestBody(sourceFileUri: Uri): RequestBody =
        object : RequestBody() {
            override fun contentType(): MediaType? = "application/octet-stream".toMediaTypeOrNull()

            override fun contentLength(): Long = file.length()

            override fun writeTo(sink: BufferedSink) {
                context.contentResolver.openInputStream(sourceFileUri)!!.use { sink.writeAll(it.source()) }
            }
        }

    private fun initHttpClient(okHttpClient: OkHttpClient, currentUser: User) {
        val builder = okHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .protocols(listOf(Protocol.HTTP_1_1))
            .sslSocketFactory(okHttpClient.sslSocketFactory, okHttpClient.x509TrustManager!!)
            .hostnameVerifier(okHttpClient.hostnameVerifier)
            .authenticator(
                RestModule.HttpAuthenticator(
                    ApiUtils.getCredentials(
                        currentUser.username,
                        currentUser.token
                    )!!,
                    "Authorization"
                )
            )
        okHttpClient.proxy?.let { builder.proxy(it) }
        this.okHttpClientNoRedirects = builder.build()
    }

    private fun createFolder(url: String) {
        val request = Request.Builder()
            .url(url)
            .method("MKCOL", null)
            .header("Authorization", ApiUtils.getCredentials(currentUser.username, currentUser.token)!!)
            .build()
        okHttpClientNoRedirects!!.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != METHOD_NOT_ALLOWED_CODE) {
                throw IOException("failed to create folder. response code: " + response.code)
            }
        }
    }

    companion object {
        private val TAG = FileUploader::class.java.simpleName
        private const val METHOD_NOT_ALLOWED_CODE: Int = 405
        private const val HTTP_CODE_NOT_FOUND: Int = 404
        private const val HTTP_CODE_CONFLICT: Int = 409
    }
}
