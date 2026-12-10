package org.bsl.carbooking.employee;
import java.util.Locale;
import java.util.Set;
/** Explicit allowlist, not a substring match: assistant TO manager is not a manager. */
public final class ApproverDesignationPolicy {
    private ApproverDesignationPolicy(){}
    private static final Set<String> ALLOWED=Set.of("asst manager","asst mgr","assistant manager","assistant mgr","deputy manager","deputy mgr","manager","mgr","sr manager","sr mgr","senior manager","senior mgr","general manager","general mgr","gm","asst general manager","assistant general manager","deputy general manager","agm","dgm","director","assistant director","asst director","deputy director","senior director","executive director","managing director","vice president","senior vice president","executive vice president","president","ceo","coo","cfo","cto","chief executive officer","chief operating officer","chief financial officer");
    public static boolean qualifies(String value){if(value==null)return false;String normalized=value.toLowerCase(Locale.ROOT).replaceAll("[.\u00a0_-]"," ").trim().replaceAll("\\s+"," ");return ALLOWED.contains(normalized);}
}
