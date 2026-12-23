package app.optagent;

import static org.junit.Assert.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.io.BufferedReader;
import java.io.StringReader;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class CreditLimitTest {
    @Test public void httpAndStreamKeepTheSameCreditLimitCode() throws Exception {
        String reason = "subscription_sharing_usage_limit_exceeded";
        String body = "{\"error\":{\"code\":\""+reason+"\"}}";
        assertEquals(reason, PlanProtocol.errorCode(body));
        String response="data: {\"type\":\"response.failed\",\"response\":"+body+"}\n\n";
        try {
            PlanProtocol.events(new BufferedReader(new StringReader(response)));
            fail("A limit must never apply a partial mutation");
        } catch (PlanProtocol.HttpFailure e) {
            assertEquals(429,e.code);
            assertEquals(reason,e.reason);
        }
    }
}
