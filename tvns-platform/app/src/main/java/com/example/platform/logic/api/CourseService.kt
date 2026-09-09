package com.example.platform.logic.api

import com.example.platform.logic.SessionDto
import com.example.platform.logic.UploadResponse
import okhttp3.MultipartBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path

interface CourseService {
    // 获取疗程下的所有会话
    @GET("api/courses/{courseId}/sessions")
    suspend fun getSessions(@Path("courseId") courseId: Long): Response<List<SessionDto>>

    // 上传 ECG 文件
    @Multipart
    @POST("api/sessions/{sessionId}/upload")
    suspend fun uploadEcg(
        @Path("sessionId") id: Long,
        @Part file: MultipartBody.Part
    ): Response<UploadResponse>
}