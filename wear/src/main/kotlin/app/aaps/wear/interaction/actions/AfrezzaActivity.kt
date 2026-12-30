package app.aaps.wear.interaction.actions

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventWearToMobile
import app.aaps.core.interfaces.rx.weardata.EventData.ActionAfrezzaPreCheck
import app.aaps.wear.R
import dev.zacsweers.metro.Inject

class AfrezzaActivity : RequestDialogActivity() {

    @Inject lateinit var rxBus: RxBus

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var requested by remember { mutableStateOf(false) }
            MaterialTheme {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(stringResource(R.string.action_afrezza))
                    listOf(4, 8, 12).forEach { units ->
                        TextButton(enabled = !requested, onClick = {
                            requested = true
                            waitForAnswer()
                            rxBus.send(EventWearToMobile(ActionAfrezzaPreCheck(units)))
                        }) { Text("$units U") }
                    }
                }
            }
        }
    }
}
