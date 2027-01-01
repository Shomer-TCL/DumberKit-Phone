package com.shomer.phone.testing

import android.content.ComponentName
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.PhoneAccountHandle
import com.shomer.phone.activities.VisualVoicemailActivity
import com.shomer.phone.helpers.ProviderVoicemailIdentity
import com.shomer.phone.helpers.VisualVoicemail.Voicemail
import com.shomer.phone.vvm.MailboxSync
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Real production UI with disposable synthetic rows, no carrier SMS, Telecom or server traffic. */
class VisualVoicemailUiFixtureActivity : VisualVoicemailActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        check(packageName.endsWith(".debug") && Build.VERSION.SDK_INT == 30 &&
            (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" || Build.FINGERPRINT.contains("generic")))
        super.onCreate(savedInstanceState)
    }
    internal override fun access(): Access {
        val account = PhoneAccountHandle(ComponentName("com.android.phone","com.android.services.telephony.TelephonyConnectionService"),"synthetic")
        val main = Handler(Looper.getMainLooper())
        val mode=intent.getStringExtra("mode")?:"inbox"
        var state=when(mode){"setup"->MailboxSync.State.NEEDS_SETUP;"offline"->MailboxSync.State.OFFLINE;else->MailboxSync.State.READY}
        val now=System.currentTimeMillis()
        fun row(id:Long,num:String,at:Long,read:Boolean,content:Boolean)=Voicemail(id,num,at,20,read,content,"",packageName,
            ProviderVoicemailIdentity(at,num,packageName,"fixture-$id",account.componentName.flattenToString(),account.id))
        val messages=mutableListOf(row(1,"5550101",now-60000,false,false),row(2,"5550102",now-120000,false,true),
            row(3,"5550103",now-86400000,true,true))
        if(mode=="empty")messages.clear()
        val lock=Any()
        val listeners=mutableSetOf<()->Unit>()
        fun changed(){main.post{listeners.toList().forEach{it()}}}
        val wav=File(cacheDir,"synthetic-vvm-20sec.wav")
        if(!wav.exists()){
            val size=20*8000*2
            val data=ByteBuffer.allocate(44+size).order(ByteOrder.LITTLE_ENDIAN)
            data.put("RIFF".toByteArray()).putInt(36+size).put("WAVEfmt ".toByteArray()).putInt(16)
            data.putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(size)
            wav.writeBytes(data.array())
        }
        return object : Access {
            override fun accounts()=listOf(account)
            override fun state(account:PhoneAccountHandle)=synchronized(lock){MailboxSync.Snapshot(state,if(state in setOf(MailboxSync.State.READY,MailboxSync.State.OFFLINE))now else null,messages.count{!it.isRead},false)}
            override fun host(account:PhoneAccountHandle)="fixture.imsvm.com"
            override fun check(account:PhoneAccountHandle):Boolean{
                synchronized(lock){state=MailboxSync.State.CHECKING};changed()
                main.postDelayed({synchronized(lock){state=MailboxSync.State.REVIEW_HOST};changed()},3500);return true
            }
            override fun allow(account:PhoneAccountHandle,host:String):Boolean{
                kotlin.check(host=="fixture.imsvm.com")
                synchronized(lock){state=MailboxSync.State.SYNCING};changed()
                main.postDelayed({synchronized(lock){state=MailboxSync.State.READY};changed()},3500);return true
            }
            override fun forget(account:PhoneAccountHandle){synchronized(lock){state=MailboxSync.State.NEEDS_SETUP;messages.clear()};changed()}
            override fun refresh(account:PhoneAccountHandle,force:Boolean){if(force)changed()}
            override fun observe(listener:()->Unit):Closeable{listeners.add(listener);return Closeable{listeners.remove(listener)}}
            override fun load()=synchronized(lock){Result.success(if(state in setOf(MailboxSync.State.READY,MailboxSync.State.OFFLINE))messages.toList()else emptyList())}
            override fun matches(message:Voicemail,account:PhoneAccountHandle)=true
            override fun pending(message:Voicemail)=false
            override fun valid(message:Voicemail)=synchronized(lock){messages.any{it.id==message.id&&it.identity==message.identity}}
            override fun audio(message:Voicemail)=Uri.fromFile(wav)
            override fun download(message:Voicemail):Boolean{
                if(mode=="offline")return false
                Thread.sleep(3500)
                synchronized(lock){val i=messages.indexOfFirst{it.id==message.id};if(i<0)return false;messages[i]=messages[i].copy(hasContent=true)}
                changed();return true
            }
            override fun mark(message:Voicemail,read:Boolean):Boolean{synchronized(lock){val i=messages.indexOfFirst{it.id==message.id};if(i<0)return false;messages[i]=messages[i].copy(isRead=read)};changed();return true}
            override fun delete(message:Voicemail):Boolean{synchronized(lock){messages.removeAll{it.id==message.id}};changed();return true}
            override fun call(account:PhoneAccountHandle?)=false
            override fun smsAllowed()=true
        }
    }
}
