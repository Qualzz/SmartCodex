package com.smartcodex.watch.data

import kotlinx.serialization.Serializable

@Serializable
data class Project(
    val cwd: String? = null,
    val name: String,
    val threadCount: Int,
    val lastActivity: Long = 0,
    val running: Boolean = false,
)

@Serializable
data class ProjectsResponse(val projects: List<Project>)

@Serializable
data class ThreadMeta(
    val id: String,
    val title: String,
    val cwd: String? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val status: String = "notLoaded",
    val running: Boolean = false,
)

@Serializable
data class ThreadsResponse(val threads: List<ThreadMeta>)

@Serializable
data class Message(
    val role: String,
    val kind: String,
    val text: String,
)

@Serializable
data class ThreadDetail(
    val id: String,
    val title: String,
    val cwd: String? = null,
    val status: String = "notLoaded",
    val messages: List<Message>,
)

@Serializable
data class ReplyResponse(val turnId: String, val status: String)

@Serializable
data class QuotaWindow(
    val usedPercent: Int = 0,
    val remainingPercent: Int = 0,
    val resetAt: Long = 0,
)

@Serializable
data class Quota(
    val planType: String? = null,
    val fiveHour: QuotaWindow? = null,
    val weekly: QuotaWindow? = null,
)

@Serializable
data class RunningStatus(
    val count: Int = 0,
    val titles: List<String> = emptyList(),
)
