package com.thinkcanvas.board

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.thinkcanvas.R
import com.thinkcanvas.theme.CanvasPalette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideSheet(saving: () -> Boolean, onStart: () -> Unit, onDismiss: () -> Unit) {
    // Read the owner at admission, including before the next recomposition after Start.
    val sheetState = rememberModalBottomSheetState(
        confirmValueChange = { it != SheetValue.Hidden || !saving() })
    fun canStart() = !saving() && sheetState.targetValue != SheetValue.Hidden
    ModalBottomSheet(onDismissRequest = { if (!saving()) onDismiss() },
        sheetState = sheetState, containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 22.dp, end = 22.dp, bottom = 22.dp)) {
            Text(stringResource(R.string.guide_title), fontSize = 18.sp, fontWeight = FontWeight.Bold,
                color = CanvasPalette.Ink)
            Spacer(Modifier.height(18.dp))
            Text(stringResource(R.string.guide_tap_blank), fontSize = 14.sp)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.guide_long_press_element), fontSize = 14.sp)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.guide_long_press_blank), fontSize = 14.sp)
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.guide_tools),
                fontSize = 12.sp, color = CanvasPalette.Muted)
            Spacer(Modifier.height(18.dp))
            Button(onClick = { if (canStart()) onStart() }, enabled = canStart(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = CanvasPalette.Ink)) {
                Text(stringResource(R.string.guide_start))
            }
        }
    }
}
