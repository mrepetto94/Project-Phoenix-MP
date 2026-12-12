package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.devil.phoenixproject.presentation.components.PhoenixScreenBackground
import com.devil.phoenixproject.presentation.components.PhoenixScreenDefaults
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import projectphoenix.shared.generated.resources.*

/** The same quiet, static launch surface during database initialization and app startup. */
@Composable
fun SplashScreen(modifier: Modifier = Modifier) {
    PhoenixScreenBackground(modifier) {
        Column(
            modifier = Modifier.align(Alignment.Center).padding(PhoenixScreenDefaults.ContentPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(PhoenixScreenDefaults.RowSpacing),
        ) {
            Image(
                painterResource(Res.drawable.phoenix_logo),
                contentDescription = stringResource(Res.string.cd_phoenix_logo),
                modifier = Modifier.size(112.dp),
            )
            Text(stringResource(Res.string.splash_title_upper), style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center)
            Text(stringResource(Res.string.splash_tagline).uppercase(), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}
