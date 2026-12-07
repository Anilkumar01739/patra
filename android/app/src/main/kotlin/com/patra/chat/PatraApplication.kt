package com.patra.chat

import android.app.Application
import com.patra.chat.data.PatraRepository

class PatraApplication : Application() {
    val repository: PatraRepository by lazy { PatraRepository(this) }
}
