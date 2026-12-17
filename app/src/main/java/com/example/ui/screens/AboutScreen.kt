package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.AlawniCard
import com.example.ui.components.SectionTitle
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.SkyBlueAccent

@Composable
fun AboutScreen() {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionTitle(
                title = "About ALAWNI VOICE",
                subtitle = "العوني الصوتي • Native Offline Android Voice Assistant"
            )
        }

        item {
            AlawniCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(id = R.drawable.img_app_icon),
                        contentDescription = "ALAWNI VOICE logo",
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("ALAWNI VOICE v1.0", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Kotlin • Jetpack Compose • Parakeet TDT-CTC 110M",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SkyBlueAccent
                        )
                    }
                }
            }
        }

        item {
            AlawniCard {
                Text("AI Engine & Licensing", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "• Speech Engine: Sherpa-ONNX 1.13.8 (offline CPU runtime)\n" +
                        "• Model: NVIDIA Parakeet TDT-CTC 110M English INT8 (ONNX transducer)\n" +
                        "• Model License: CC BY 4.0\n" +
                        "• Execution: CPU-first ONNX Runtime (no cloud ASR, no API keys)",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        item {
            AlawniCard {
                Text("Security & Privacy Guarantees", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "• Microphone activates only when explicitly tapped.\n" +
                        "• Zero audio leaves your device.\n" +
                        "• Whitelisted Kotlin Command Engine only (no shell/root execution).\n" +
                        "• Accessibility automation automatically refuses password and payment screens.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = EmeraldPrimary
                )
            }
        }

        item {
            AlawniCard {
                Text("How to Install Parakeet English", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "1. Open AI MODEL MANAGER.\n" +
                        "2. Download the Parakeet English package (~136.5 MB). It contains encoder.int8.onnx, decoder.int8.onnx, joiner.int8.onnx, and tokens.txt.\n" +
                        "3. Wait for SHA-256 & binary verification to pass.\n" +
                        "4. Enable Microphone & Overlay permissions, then toggle Floating Voice Button.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
