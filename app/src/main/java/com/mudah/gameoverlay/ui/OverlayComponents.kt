package com.mudah.gameoverlay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudah.gameoverlay.model.*
import com.mudah.gameoverlay.viewmodel.*

@Composable
fun ShizukuStatusHeader(status:ShizukuStatus,angleAvailable:Boolean,isLoading:Boolean,onRequestPermission:()->Unit,onOpenShizuku:()->Unit,onRefresh:()->Unit,onReapplyAll:()->Unit){
    Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerHigh)){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){Text("Shizuku · $status",fontWeight=FontWeight.SemiBold);Text(if(angleAvailable) "ANGLE Available" else "ANGLE Unavailable",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                IconButton(onClick=onReapplyAll,enabled=!isLoading&&status==ShizukuStatus.READY){Icon(Icons.Rounded.Sync,"Reapply saved")}
                IconButton(onClick=onRefresh,enabled=!isLoading){Icon(Icons.Rounded.Refresh,"Refresh")}
            }
            if(status!=ShizukuStatus.READY) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                if(status==ShizukuStatus.PERMISSION_DENIED) Button(onClick=onRequestPermission){Text("Grant permission")}
                OutlinedButton(onClick=onOpenShizuku){Text("Open Shizuku")}
            }
        }
    }
}

@Composable
fun FilterAndSearchBar(query:String,activeFilter:AppFilter,onQueryChange:(String)->Unit,onFilterChange:(AppFilter)->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        OutlinedTextField(query,onQueryChange,Modifier.fillMaxWidth(),singleLine=true,leadingIcon={Icon(Icons.Rounded.Search,null)},placeholder={Text("Search apps")},shape=RoundedCornerShape(28.dp))
        LazyRow(contentPadding=PaddingValues(end=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){items(AppFilter.entries){f->FilterChip(f==activeFilter,{onFilterChange(f)},label={Text(f.label,maxLines=1,softWrap=false)})}}
    }
}

@Composable
fun AppOverlayRow(item:InstalledAppItem,onClick:()->Unit){
    val active=item.activeRecord?.modes?.get(item.savedOverride?.mode?:2)?:item.activeRecord?.modes?.values?.firstOrNull()
    val status=when{active!=null->"M${active.mode} · ${active.scaling?: "default"}x · FPS ${active.fps?: "Game/OEM"}";item.savedOverride!=null->"Saved · unverified";else->"Not configured"}
    Card(Modifier.fillMaxWidth().clickable { onClick() },shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainer)){
        Row(Modifier.padding(13.dp),verticalAlignment=Alignment.CenterVertically){
            val bitmap=remember(item.packageName,item.icon){item.icon?.asImageBitmap()}
            if(bitmap!=null) Image(bitmap,item.label,Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))) else Surface(Modifier.size(48.dp),shape=RoundedCornerShape(12.dp)){Icon(Icons.Rounded.Android,null,Modifier.padding(10.dp))}
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(item.label,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(item.packageName,fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){AssistChip(onClick,label={Text(status,maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis)});if(item.savedOverride?.forceSupported==true) AssistChip(onClick,label={Text("Force req.",maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis)})}
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverlayConfigSheet(item:InstalledAppItem,angleAvailable:Boolean,onDismiss:()->Unit,onApply:(Int,String,String,Boolean,Boolean)->Unit,onReset:()->Unit){
    var mode by remember(item.packageName){mutableIntStateOf(item.savedOverride?.mode?:2)}
    var scale by remember(item.packageName){mutableFloatStateOf(item.savedOverride?.downscaleFactor?.toFloatOrNull()?:0.7f)}
    var fps by remember(item.packageName){mutableStateOf(item.savedOverride?.fps?: "60")}
    var angle by remember(item.packageName){mutableStateOf(item.savedOverride?.useAngle==true&&angleAvailable)}
    val snapped=((scale*20).toInt()/20f).coerceIn(.3f,1f)
    ModalBottomSheet(onDismissRequest=onDismiss){
        Column(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text(item.label,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            Text(item.packageName,fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf(1 to "Standard",2 to "Performance",3 to "Battery").forEach{(id,label)->FilterChip(mode==id,{mode=id},label={Text(label)})}}
            Text("Downscale · ${"%.2f".format(snapped)}")
            Slider(scale,{scale=it},valueRange=.3f..1f)
            LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){items(listOf("disable","30","45","60","90","120")){value->FilterChip(fps==value,{fps=value},label={Text(if(value=="disable") "FPS Off" else "$value FPS")})}}
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Use ANGLE");Text(if(angleAvailable) "ANGLE package detected" else "Unavailable on this ROM",style=MaterialTheme.typography.bodySmall)};Switch(angle&&angleAvailable,{angle=it},enabled=angleAvailable)}
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onReset,Modifier.weight(1f)){Text("Reset")}
                Button({onApply(mode,"%.2f".format(snapped),fps,angle,true);onDismiss()},Modifier.weight(1.5f)){Text("Apply & Force Stop")}
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
fun ConsoleLogSection(logs:List<ConsoleLogEntry>){
    val latest=logs.firstOrNull { it.targetPackage != null } ?: logs.firstOrNull() ?: return
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){
        Column(
            Modifier.fillMaxWidth().heightIn(max=280.dp).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement=Arrangement.spacedBy(4.dp)
        ){
            Text(
                "Console · ${latest.targetPackage ?: "system"}" + if (latest.exitCode >= 0) " · exit ${latest.exitCode}" else "",
                fontWeight=FontWeight.SemiBold
            )
            Text(latest.command,fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
            if(latest.stage != null) Text("Status: ${latest.stage}",fontWeight=FontWeight.Medium)
            if(latest.stdout.isNotBlank()) Text(latest.stdout,style=MaterialTheme.typography.bodySmall)
            if(latest.stderr.isNotBlank()) Text(latest.stderr,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
        }
    }
}
