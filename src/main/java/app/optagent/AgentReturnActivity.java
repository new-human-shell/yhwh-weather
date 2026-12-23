package app.optagent;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** The browser link may only return to an already open screen. The
 * authorization result enters the app via the temporary loopback socket. */
public final class AgentReturnActivity extends Activity {
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        Intent i=getIntent();
        if (ChatAssistant.hasOpenScreen() && i!=null && Intent.ACTION_VIEW.equals(i.getAction())
                && (AgentActivity.RETURN_SCHEME+"://return/").equals(i.getDataString())) {
            startActivity(new Intent(this, AgentActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
        finish();
    }
}
