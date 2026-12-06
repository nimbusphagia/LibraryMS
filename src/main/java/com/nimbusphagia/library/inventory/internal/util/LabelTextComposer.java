package com.nimbusphagia.library.inventory.internal.util;

import com.nimbusphagia.library.catalog.LabelPart;
import com.nimbusphagia.library.inventory.internal.entity.LabelLayout;
import com.nimbusphagia.library.inventory.internal.entity.LabelLayout.PartRule;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class LabelTextComposer {

  // Stands for the copy number in a pattern's template; a control character no label shows
  public static final String COPY_NUMBER_MARK = "\u001F";

  private LabelTextComposer() {}

  // Lines joined with " / ". A null copy number leaves it out, which gives the code a book's
  // copies share.
  public static String compose(
      LabelLayout layout, Map<LabelPart, String> values, Integer copyNumber) {
    return String.join(" / ", lines(layout, values, copyNumber));
  }

  // The text with COPY_NUMBER_MARK for the copy number, so the database can compose any copy's
  // text by replacing it
  public static String template(LabelLayout layout, Map<LabelPart, String> values) {
    return String.join(" / ", lines(layout, values, COPY_NUMBER_MARK));
  }

  // Parts without a value and lines left empty are skipped
  public static List<String> lines(
      LabelLayout layout, Map<LabelPart, String> values, Integer copyNumber) {
    return lines(layout, values, copyNumber == null ? null : String.valueOf(copyNumber));
  }

  private static List<String> lines(
      LabelLayout layout, Map<LabelPart, String> values, String copyNumber) {
    List<String> lines = new ArrayList<>();
    for (LabelLayout.Line line : layout.lines()) {
      List<String> pieces = new ArrayList<>();
      for (PartRule rule : line.parts()) {
        String value =
            rule.part() == LabelPart.COPY_NUMBER ? copyNumber : values.get(rule.part());
        if (value != null) {
          pieces.add(rule.prefix() == null ? value : rule.prefix() + value);
        }
      }
      if (!pieces.isEmpty()) {
        lines.add(String.join(line.separator(), pieces));
      }
    }
    return lines;
  }
}
