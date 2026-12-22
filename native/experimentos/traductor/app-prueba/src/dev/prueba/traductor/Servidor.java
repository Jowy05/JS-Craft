package dev.prueba.traductor;
import android.app.*; import android.content.*; import android.content.pm.ServiceInfo; import android.os.*; import java.io.*;
public class Servidor extends Service {
  static native int chdir(String s);
  @Override public IBinder onBind(Intent i){ return null; }
  @Override public int onStartCommand(Intent i,int f,int id){ NotificationManager n=getSystemService(NotificationManager.class); n.createNotificationChannel(new NotificationChannel("s","Servidor",2)); Notification x=new Notification.Builder(this,"s").setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Servidor").build(); if(Build.VERSION.SDK_INT>=34) startForeground(1,x,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE); else startForeground(1,x);
    PowerManager.WakeLock w=getSystemService(PowerManager.class).newWakeLock(1,"trad:s"); w.acquire(3600000);
    new Thread(null,()->{ try { File d=new File(getFilesDir(),"m2"); File z=new File(d,"dex/todo.zip"); z.setReadOnly(); long t=SystemClock.elapsedRealtime();
      ClassLoader l=new dalvik.system.PathClassLoader(z+":"+d+"/res",ClassLoader.getSystemClassLoader().getParent()); System.setProperty("jsc.props",d+"/jsc.properties"); System.setProperty("jsc.mem","5"); System.setProperty("jsc.limite","true"); System.setProperty("user.dir",d.toString()); System.setOut(new PrintStream(new OutputStream(){ final ByteArrayOutputStream b=new ByteArrayOutputStream(); public synchronized void write(int c){ if(c=='\n'){ String s=b.toString(); b.reset(); if(!s.startsWith("\tat ")) android.util.Log.i("TRAD",s); } else b.write(c); } },true));
      System.loadLibrary("cd"); chdir(d.toString()); Thread.currentThread().setContextClassLoader(l); l.loadClass("jsc.Main").getMethod("main",String[].class).invoke(null,(Object)new String[]{"nogui"}); android.util.Log.i("TRAD","main vuelve "+(SystemClock.elapsedRealtime()-t)); } catch(Throwable e){ android.util.Log.e("TRAD","dentro",e); } },"arranque",16<<20).start(); return START_NOT_STICKY; }
}
