package app.optagent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** A browser on top of the editor can otherwise put the loopback listener
 * in a frozen cached process. No OAuth material is passed in any Intent. */
public final class PlanLoginService extends Service {
    private static final String CHANNEL="agent.browser.signin";
    private static final Object lock=new Object();
    private static int sequence;
    private static FutureTask<Boolean> waiting;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable expire=this::finish;

    // The caller runs on the account executor, while the Activity is still visible.
    static int start(Context app)throws Exception{
        int attempt;
        FutureTask<Boolean> ready=new FutureTask<>(()->true);
        synchronized(lock){
            attempt=++sequence;
            waiting=ready;
        }
        try{
            Intent start=new Intent(app,PlanLoginService.class).putExtra("attempt",attempt);
            if(Build.VERSION.SDK_INT>=26) app.startForegroundService(start);
            else app.startService(start);
            if(!ready.get(10,TimeUnit.SECONDS))throw new IllegalStateException();
            return attempt;
        }catch(Exception e){
            end(app,attempt);
            throw new PlanProtocol.Notice("Android could not keep the sign-in active. Return to "+AgentActivity.APP_NAME+" and try again.");
        }
    }

    static void end(Context app,int attempt){
        synchronized(lock){
            if(sequence!=attempt)return;
            waiting=null;
            app.stopService(new Intent(app,PlanLoginService.class));
        }
    }

    @Override public int onStartCommand(Intent intent,int flags,int startId){
        synchronized(lock){
            if(waiting==null||intent==null||intent.getIntExtra("attempt",-1)!=sequence){
                stopSelfResult(startId);
                return START_NOT_STICKY;
            }
            try{
                Notification.Builder builder;
                if(Build.VERSION.SDK_INT>=26) {
                    NotificationManager service=getSystemService(NotificationManager.class);
                    service.createNotificationChannel(new NotificationChannel(CHANNEL,
                        "ChatGPT sign-in",NotificationManager.IMPORTANCE_LOW));
                    builder=new Notification.Builder(this,CHANNEL);
                }else builder=new Notification.Builder(this).setPriority(Notification.PRIORITY_LOW);
                PendingIntent open=PendingIntent.getActivity(this,0,
                    new Intent(this,AgentActivity.class).setAction(Intent.ACTION_MAIN)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
                Notification n=builder
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle("Connecting "+AgentActivity.APP_NAME+" to ChatGPT")
                    .setContentText("Finish in your browser, then tap to return to "+AgentActivity.APP_NAME+".")
                    .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).build();
                startForeground(27112,n);
                handler.removeCallbacks(expire);
                // Independent backstop for a stalled network or a lost browser.
                handler.postDelayed(expire,12*60_000L);
                waiting.run();
            }catch(RuntimeException denied){
                waiting.cancel(false);
                finish();
            }
        }
        return START_NOT_STICKY;
    }

    private void finish(){stopForeground(true);stopSelf();}
    @Override public void onDestroy(){handler.removeCallbacks(expire);super.onDestroy();}
    @Override public IBinder onBind(Intent intent){return null;}
}
