package org.bsl.carbooking.car;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CarLocationMailDisplayTest {
 @Test void stylesNameAndAddressSeparatelyAndEscapesHtml(){
  String html=CarLocationMailDisplay.location("Office — <script>alert(1)</script> & Street");
  assertTrue(html.contains("font-weight:700;"));assertTrue(html.contains("font-size:12px;"));assertTrue(html.contains("font-weight:400;"));
  assertTrue(html.contains("&lt;script&gt;"));assertFalse(html.contains("<script>"));
  assertFalse(CarLocationMailDisplay.location("Legacy office").contains("font-weight:400;"));
  assertTrue(CarLocationMailDisplay.route("A — Street A → B — Street B").contains("&#8595;"));
  assertTrue(CarLocationMailDisplay.additional("Return leg\nPickup location: A — Street A\nDestination: B — Street B").contains("font-weight:400;"));
 }
}
