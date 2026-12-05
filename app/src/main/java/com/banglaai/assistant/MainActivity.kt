
package com.banglaai.assistant

import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val tts = TextToSpeech(this) {
            if (it == TextToSpeech.SUCCESS) {
                ttsSafeLanguage()
            }
        }

        setContent {
            AssistantScreen(
                speak = { text ->
                    tts.speak(
                        text,
                        TextToSpeech.QUEUE_FLUSH,
                        null,
                        "assistant_reply"
                    )
                }
            )
        }
    }

    private fun ttsSafeLanguage() {
        // বাংলা Voice configuration
    }
}

@Composable
fun AssistantScreen(speak: (String) -> Unit) {

    var message by remember { mutableStateOf("") }
    var messages by remember {
        mutableStateOf(
            listOf("AI: আসসালামু আলাইকুম! আমি তোমার বাংলা AI Assistant।")
        )
    }

    val bg = Color(0xFF0B0D16)
    val purple = Color(0xFF8B5CF6)

    MaterialTheme {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bg)
                .padding(18.dp)
        ) {

            Text(
                "BANGLA AI",
                color = Color.White,
                fontSize = 25.sp
            )

            Text(
                "তোমার ব্যক্তিগত AI Assistant",
                color = Color.LightGray,
                fontSize = 13.sp
            )

            Spacer(Modifier.height(25.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(125.dp)
                            .background(purple, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("AI", color = Color.White, fontSize = 42.sp)
                    }

                    Spacer(Modifier.height(15.dp))

                    Text(
                        "আমি তোমার কথা শুনছি",
                        color = Color.White,
                        fontSize = 18.sp
                    )

                    Spacer(Modifier.height(18.dp))

                    LazyColumn {
                        items(messages) {
                            Text(
                                it,
                                color = Color.White,
                                modifier = Modifier.padding(7.dp)
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    placeholder = {
                        Text("বাংলায় কিছু লিখো...")
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(20.dp)
                )

                Spacer(Modifier.width(8.dp))

                Button(
                    onClick = {
                        if (message.isNotBlank()) {
                            val userText = message
                            messages = messages + "তুমি: $userText"

                            val reply = "তোমার নির্দেশ পেয়েছি। AI সংযোগ পরবর্তী ধাপে যুক্ত হবে।"
                            messages = messages + "AI: $reply"

                            speak(reply)
                            message = ""
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = purple
                    )
                ) {
                    Text("➤")
                }
            }

            Spacer(Modifier.height(12.dp))

            Text(
                "বাংলা AI • Voice • Smart Phone Control",
                color = Color.Gray,
                fontSize = 11.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}
