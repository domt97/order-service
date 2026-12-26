package com.dotran.oms.order.application.support;

import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import lombok.experimental.UtilityClass;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** The limits of a delivery address (BR-ORD-15), the same for a delivery quote and a checkout. */
@UtilityClass
public class AddressRules {

    private static final int MAX_LINE = 255;
    private static final int MAX_AREA = 100;
    private static final int MAX_POSTAL_CODE = 20;
    private static final Pattern COUNTRY = Pattern.compile("^[A-Z]{2}$");

    /** The names of the fields that break a limit, never their values (personal data). */
    public static List<String> brokenFields(PlaceCheckoutCmd.Address a) {
        List<String> broken = new ArrayList<>();
        check(broken, "line1", ContractText.valid(a.line1(), MAX_LINE, true));
        check(broken, "line2", ContractText.valid(a.line2(), MAX_LINE, false));
        check(broken, "ward", ContractText.valid(a.ward(), MAX_AREA, false));
        check(broken, "district", ContractText.valid(a.district(), MAX_AREA, false));
        check(broken, "city", ContractText.valid(a.city(), MAX_AREA, true));
        check(broken, "country", a.country() != null && COUNTRY.matcher(a.country()).matches());
        check(broken, "postalCode", ContractText.valid(a.postalCode(), MAX_POSTAL_CODE, false));
        return broken;
    }

    private static void check(List<String> broken, String field, boolean valid) {
        if (!valid) {
            broken.add(field);
        }
    }
}
