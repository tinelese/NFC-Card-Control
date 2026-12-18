package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.telephony.CellInfo;
import java.util.List;
import java.util.Random;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.CellIdentityNrBuilder;
import org.robolectric.shadows.CellInfoNrBuilder;
import org.robolectric.shadows.CellSignalStrengthNrBuilder;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class CellIdentityBoundaryTest {
    @Test public void nrIdentityHasItsOwnUnavailableSentinelInRawAndMeasuredData() {
        long now = 200_000;
        for (long id : new long[]{0, Integer.MAX_VALUE, 1L + Integer.MAX_VALUE, (1L << 36) - 1, Long.MAX_VALUE}) {
            var identity = CellIdentityNrBuilder.newBuilder().setMcc("460").setMnc("001")
                .setTac(0xffffff).setNci(id).build();
            var strength = CellSignalStrengthNrBuilder.newBuilder().setSsRsrp(-99).build();
            List<CellInfo> rows = List.of(CellInfoNrBuilder.newBuilder().setTimeStampNanos((now - 1) * 1_000_000)
                .setCellIdentity(identity).setCellSignalStrength(strength).build());
            Bundle signals = new Bundle(), times = new Bundle(), result = new Bundle();
            CellEnvironment.read(rows, signals, times, result, now, "callback");
            assertEquals(id != Long.MAX_VALUE, CellEnvironment.hasRecentMeasurement(rows, now, 2));
            if (id == Long.MAX_VALUE) {
                assertTrue(signals.isEmpty());
                assertEquals(1, result.getInt("cellInvalid"));
            } else {
                String key = "t:nr:460:001:16777215:" + id;
                assertEquals(-99, signals.getInt(key));
                assertEquals(now - 1, times.getLong(key));
                assertEquals(Long.toString(id), result.getBundle("signalDetails").getBundle(key).getString("cellId"));
            }
        }
    }

    @Test public void networkIdentitiesFollowTheFiveAndroidTechnologyRangesAcrossTenThousandInputs() {
        Random random = new Random(0x0985);
        String[] rats = {"gsm", "lte", "wcdma", "td", "nr"};
        int[] bits = {16, 28, 28, 28, 36};
        String[] codes = {"0", "01", "001", "460", "0123", "+01", "0１", " 01", "", null};
        for (int i = 0; i < 10000; i++) {
            int kind = i % rats.length;
            long max = (1L << bits[kind]) - 1;
            int maxArea = kind == 4 ? 16777215 : 65535;
            long id = switch (random.nextInt(8)) {
                case 0 -> -1; case 1 -> max; case 2 -> max + 1; case 3 -> Integer.MAX_VALUE;
                case 4 -> Long.MAX_VALUE; default -> random.nextLong(max + 1);
            };
            int area = switch (random.nextInt(5)) {
                case 0 -> -1; case 1 -> maxArea; case 2 -> maxArea + 1; default -> random.nextInt(maxArea + 1);
            };
            String mcc = random.nextBoolean() ? "460" : codes[random.nextInt(codes.length)];
            String mnc = random.nextBoolean() ? "00" : codes[random.nextInt(codes.length)];
            boolean valid = mcc != null && mcc.matches("[0-9]{3}") && mnc != null && mnc.matches("[0-9]{2,3}")
                && id >= 0 && id <= max && area >= 0 && area <= maxArea;
            String expected = valid ? rats[kind] + ":" + mcc + ":" + mnc + ":" + area + ":" + id : "";
            assertEquals("case " + i, expected, CellEnvironment.key(rats[kind], mcc, mnc, area, id));
        }
    }
}
