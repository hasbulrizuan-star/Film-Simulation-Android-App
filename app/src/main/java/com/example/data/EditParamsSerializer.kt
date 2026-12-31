package com.example.data

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

object EditParamsSerializer {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val adapter = moshi.adapter(EditParams::class.java)

    fun toJson(params: EditParams): String = adapter.toJson(params)

    fun fromJson(json: String): EditParams? = runCatching {
        adapter.fromJson(json)
    }.getOrNull()
}
