package com.aliothmoon.maafw.prism

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowOutward
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.aliothmoon.maafw.BuildConfig
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.i18n.asString
import com.aliothmoon.maafw.session.ServiceStatus
import com.aliothmoon.maafw.session.StatusTone

@Composable
private fun NightSky(modifier: Modifier) {
    Canvas(modifier.background(Brush.linearGradient(listOf(Color(0xFF23265D), Color(0xFF44448D), Color(0xFFC77AA6))))) {
        val w = size.width
        val h = size.height
        val pivot = Offset(w*.78f, h*.5f)
        drawCircle(Brush.radialGradient(listOf(Color(0xFFFFB6CC), Color.Transparent), pivot, h*.8f), h*.8f, pivot)
        rotate(-23f, pivot) {
            for (i in 0..3) {
                val radius = h*(.34f+i*.072f)
                drawOval(Color.White.copy(alpha = if (i == 1) .5f else .17f),
                    pivot-Offset(w*.55f,radius), Size(w*1.1f,radius*2), style=Stroke(if(i==1) 1.1.dp.toPx() else .6.dp.toPx()))
            }
        }
        for (i in 0..38) {
            val x = w*((i*73+31)%101)/100f
            val y = h*((i*37+3)%97)/96f
            drawCircle(Color.White.copy(alpha=if(x<w*.5f) .2f else .58f), (.5f+i%3*.32f).dp.toPx(), Offset(x,y))
        }
        for ((x,y) in listOf(.55f to .19f,.94f to .31f,.51f to .7f,.87f to .12f)) {
            val point = Offset(w*x,h*y)
            val r = if (x>.9f) 7.dp.toPx() else 4.dp.toPx()
            drawPath(Path().apply {
                moveTo(point.x, point.y-r*1.45f)
                for (side in listOf(1,-1)) {
                    quadraticTo(point.x,point.y,point.x+r*side,point.y)
                    quadraticTo(point.x,point.y,point.x,point.y+r*1.45f*side)
                }
                close()
            },Color.White)
        }
    }
}

@Composable
fun PrismBanner(label: String, screen: String, status: ServiceStatus) {
    val shape = RoundedCornerShape(22.dp)
    Box(Modifier.fillMaxWidth().clip(shape).border(1.dp, Color.White.copy(.16f), shape)) {
        NightSky(Modifier.matchParentSize())
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
            Image(painterResource(R.drawable.madoka_chibi), null,
                Modifier.offset(5.dp, 11.dp).requiredSize(142.dp))
        }
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            0f to Color(0xAA191C4C), .43f to Color(0x88242660), .72f to Color.Transparent)))
        Column(Modifier.fillMaxWidth(.66f).heightIn(min = 158.dp).padding(start=18.dp, top=17.dp, bottom=16.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Image(painterResource(R.drawable.prism_mark), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("SONG FOR PRISM", fontSize=10.sp, letterSpacing=1.4.sp,
                    color=Color(0xFFF1DEFF), fontWeight=FontWeight.Bold)
            }
            Text(label, fontWeight=FontWeight.Black, fontSize=28.sp, lineHeight=36.sp,
                letterSpacing=(-.8).sp, color=Color.White)
            Row(verticalAlignment=Alignment.CenterVertically, modifier=Modifier.padding(top=3.dp)) {
                Icon(Icons.Rounded.AspectRatio, null, Modifier.size(15.dp), tint=Color(0xFFCED6FF))
                Text("  $screen   ·   v${BuildConfig.VERSION_CODE}", color=Color(0xFFE0E6FF), fontSize=12.sp)
            }
            Spacer(Modifier.height(15.dp))
            val accent = when (status.tone) {
                StatusTone.Primary -> Color(0xFF78F2DB)
                StatusTone.Warning -> Color(0xFFFFD389)
                StatusTone.Error -> Color(0xFFFF9BAF)
                else -> Color(0xFFE3DDFD)
            }
            Row(Modifier.background(Color(0x8020244D),CircleShape)
                .border(1.dp,accent.copy(.29f),CircleShape).padding(horizontal=11.dp, vertical=5.dp),
                verticalAlignment=Alignment.CenterVertically) {
                if (status.busy) CircularProgressIndicator(Modifier.size(10.dp), color=accent, strokeWidth=1.5.dp)
                else Box(Modifier.size(7.dp).background(accent,CircleShape))
                Spacer(Modifier.width(7.dp))
                Text(status.text.asString(), color=accent, fontSize=12.sp, fontWeight=FontWeight.SemiBold)
            }
        }
    }
}

@Composable
fun PrismHeading(title: String) {
    Row(Modifier.padding(top=5.dp),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(4.dp,16.dp).background(Brush.verticalGradient(listOf(
            Color(0xFFFF8FAC),MaterialTheme.colorScheme.primary)),CircleShape))
        Spacer(Modifier.width(9.dp))
        Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
    }
}

@Composable
fun PrismTile(title: String, icon: ImageVector, description: String, onClick: () -> Unit,
              modifier: Modifier = Modifier, live: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.onSurface.luminance() > .5f
    val accent = if(live) {
        if(dark) Color(0xFFFFA7C4) else Color(0xFFAE2A60)
    } else if(dark) Color(0xFF8ADFFF) else Color(0xFF126387)
    val shape = RoundedCornerShape(18.dp)
    Column(modifier.clip(shape).background(colors.surface)
        .background(Brush.linearGradient(listOf(accent.copy(.14f),accent.copy(.018f))))
        .border(1.dp,accent.copy(.22f),shape).clickable(onClick=onClick).padding(13.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
            verticalAlignment=Alignment.CenterVertically) {
            Icon(icon,null,Modifier.background(accent.copy(.14f),RoundedCornerShape(11.dp))
                .padding(7.dp).size(21.dp),tint=accent)
            Icon(Icons.Rounded.ArrowOutward,null,Modifier.size(18.dp),tint=accent)
        }
        Spacer(Modifier.height(9.dp))
        Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold,color=colors.onSurface)
        Text(description,fontSize=11.sp,lineHeight=16.sp,color=colors.onSurfaceVariant)
    }
}

@Composable
fun PrismStandby() {
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
        NightSky(Modifier.matchParentSize())
        Image(painterResource(R.drawable.prism_mark),null,Modifier.fillMaxHeight(.48f))
    }
}
