/*
 *************************************************************************
 * The contents of this file are subject to the Etendo License
 * (the "License"), you may not use this file except in compliance with
 * the License.
 * You may obtain a copy of the License at
 * https://github.com/etendosoftware/etendo_core/blob/main/legal/Etendo_license.txt
 * Software distributed under the License is distributed on an
 * "AS IS" basis, WITHOUT WARRANTY OF ANY KIND, either express or
 * implied. See the License for the specific language governing rights
 * and limitations under the License.
 * All portions are Copyright © 2021–2026 FUTIT SERVICES, S.L
 * All Rights Reserved.
 * Contributor(s): Futit Services S.L.
 *************************************************************************
 */
package com.etendoerp.copilot.toolpack.webhooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.codehaus.jettison.json.JSONArray;
import org.codehaus.jettison.json.JSONObject;
import org.hibernate.Session;
import org.junit.Test;
import org.openbravo.base.model.Entity;
import org.openbravo.base.model.ModelProvider;
import org.openbravo.base.weld.test.WeldBaseTest;
import org.openbravo.dal.core.OBContext;
import org.openbravo.dal.service.OBDal;
import org.openbravo.model.ad.datamodel.Table;
import org.openbravo.test.base.TestConstants;

/**
 * Tests for the search paths and package-private helpers of {@link SimSearch}.
 *
 * @covers com.etendoerp.copilot.toolpack.webhooks.SimSearch
 */
public class SimSearchHelpersTest extends WeldBaseTest {

  private static final String AD_TABLE = "ad_table";
  private static final String SIMILARITY_PERCENT = "similarity_percent";
  private static final String TEXT_SIMILARITY_PERCENT = "text_similarity_percent";
  private static final String EXACT_MATCH = "exact_match";
  private static final String FULL_PERCENT = "100.0000%";
  private static final String MATCH_TYPE = "match_type";
  private static final String C_ORDER = "C_Order";
  private static final String C_ORDER_LINE = "C_OrderLine";
  private static final String METER = "Meter";
  private static final String FOLDED_NAME = SimSearch.foldedUpper("t.name");
  private static final String FOLDED_TERM = SimSearch.foldedUpper(":term");

  /**
   * Covers all flag combinations of buildIndexedSql: single/multi column, client/org enabled
   * or not, and operator predicates on/off.
   */
  @Test
  public void buildIndexedSqlBranches() {
    String sqlAll = SimSearch.buildIndexedSql(AD_TABLE, "ad_table_id",
        Arrays.asList("name"), true, true, true, true);
    assertTrue(sqlAll.contains("ad_client_id in (:clients)"));
    assertTrue(sqlAll.contains("ad_org_id in (:orgs)"));
    assertTrue(sqlAll.contains("upper(t.name) % upper(:term)"));
    assertTrue(sqlAll.contains("upper(:term) <% upper(t.name)"));
    assertTrue(sqlAll.contains("similarity(upper(t.name), upper(:term))"));
    assertTrue(sqlAll.contains("> :minPct"));
    assertTrue(sqlAll.contains("limit :qty"));

    String sqlMinimal = SimSearch.buildIndexedSql("m_product", "m_product_id",
        Arrays.asList("value", "name"), false, false, false, false);
    assertFalse(sqlMinimal.contains("ad_client_id"));
    assertFalse(sqlMinimal.contains("ad_org_id"));
    assertFalse(sqlMinimal.contains(" % "));
    assertFalse(sqlMinimal.contains("<%"));
    assertTrue(sqlMinimal.contains("similarity(upper(t.value), upper(:term))"));
    assertTrue(sqlMinimal.contains("similarity(upper(t.name), upper(:term))"));

    String sqlClientOnly = SimSearch.buildIndexedSql(AD_TABLE, "ad_table_id",
        Arrays.asList("name"), true, false, false, false);
    assertTrue(sqlClientOnly.contains("ad_client_id in (:clients)"));
    assertFalse(sqlClientOnly.contains("ad_org_id"));
  }

  /**
   * Inactive records must not be candidates: the active predicate is emitted only for entities
   * whose table has an isactive column, whatever the client/org/operator flags are.
   */
  @Test
  public void buildIndexedSqlFiltersActiveOnlyWhenEnabled() {
    String active = "t.isactive = 'Y'";
    List<String> cols = Arrays.asList("name");
    assertTrue(SimSearch.buildIndexedSql(AD_TABLE, "ad_table_id", cols, true, true, true, true).contains(active));
    assertTrue(SimSearch.buildIndexedSql(AD_TABLE, "ad_table_id", cols, true, false, true, false).contains(active));
    assertTrue(SimSearch.buildIndexedSql(AD_TABLE, "ad_table_id", cols, false, true, true, false).contains(active));
    assertTrue(SimSearch.buildIndexedSql(AD_TABLE, "ad_table_id", cols, false, false, true, false).contains(active));
    assertFalse(SimSearch.buildIndexedSql(AD_TABLE, "ad_table_id", cols, true, true, false, true).contains("isactive"));
    assertFalse(SimSearch.buildIndexedSql(AD_TABLE, "ad_table_id", cols, false, false, false, false)
        .contains("isactive"));
    // the predicate sits in the where clause, before the similarity inclusion test
    String sql = SimSearch.buildIndexedSql(AD_TABLE, "ad_table_id", cols, false, false, true, false);
    assertTrue(sql.indexOf(active) < sql.indexOf("> :minPct"));
    assertTrue(sql.contains("where t.isactive = 'Y' and "));
  }

  /**
   * Indexed path against real AD_TABLE rows: the name equal to the term comes first as "exact",
   * and every name that merely contains it ("C_OrderLine", "C_OrderTax"...) follows as "fuzzy"
   * with its trigram score untouched, so callers' similarity thresholds keep their meaning.
   */
  @Test
  public void indexedSearchRanksExactNameFirstAndLabelsTheRestFuzzy() throws Exception {
    JSONArray result = searchAdTable(C_ORDER);

    JSONObject first = result.getJSONObject(0);
    assertEquals(C_ORDER, first.getString("name"));
    assertEquals(FULL_PERCENT, first.getString(SIMILARITY_PERCENT));
    assertTrue(first.getBoolean(EXACT_MATCH));
    assertEquals(SimSearch.MATCH_EXACT, first.getString(MATCH_TYPE));
    assertTrue("the term must also match names that contain it", result.length() > 1);
    for (int i = 1; i < result.length(); i++) {
      JSONObject other = result.getJSONObject(i);
      assertFalse(other.getBoolean(EXACT_MATCH));
      assertEquals(other.getString("name"), SimSearch.MATCH_FUZZY, other.getString(MATCH_TYPE));
    }
  }

  /** Case and surrounding/inner whitespace in the term do not break the exact match. */
  @Test
  public void indexedSearchExactMatchIgnoresCaseAndWhitespace() throws Exception {
    JSONObject first = searchAdTable("\t c_ORDER  ").getJSONObject(0);
    assertEquals(C_ORDER, first.getString("name"));
    assertEquals(SimSearch.MATCH_EXACT, first.getString(MATCH_TYPE));
  }

  /** A term that differs only by accents still ranks the record first, labelled "normalized". */
  @Test
  public void indexedSearchLabelsAccentOnlyDifferenceNormalized() throws Exception {
    JSONObject first = searchAdTable("C_Ordér").getJSONObject(0);
    assertEquals(C_ORDER, first.getString("name"));
    assertFalse(first.getBoolean(EXACT_MATCH));
    assertEquals(SimSearch.MATCH_NORMALIZED, first.getString(MATCH_TYPE));
  }

  @Test
  public void fallbackSearchPromotesExactNameAndReportsWholeTextSimilarity() throws Exception {
    JSONArray result = searchAdTablesThroughFallback(C_ORDER);

    JSONObject exact = result.getJSONObject(0);
    assertEquals(C_ORDER, exact.getString("name"));
    assertEquals(FULL_PERCENT, exact.getString(TEXT_SIMILARITY_PERCENT));
    assertEquals(SimSearch.MATCH_EXACT, exact.getString(MATCH_TYPE));
    assertTrue(exact.getBoolean(EXACT_MATCH));

    JSONObject contained = result.getJSONObject(1);
    assertEquals(C_ORDER_LINE, contained.getString("name"));
    assertEquals(SimSearch.MATCH_FUZZY, contained.getString(MATCH_TYPE));
    assertFalse(contained.getBoolean(EXACT_MATCH));
    String textPercent = contained.getString(TEXT_SIMILARITY_PERCENT);
    assertTrue(new BigDecimal(textPercent.substring(0, textPercent.length() - 1))
        .compareTo(BigDecimal.valueOf(100)) < 0);
  }

  @Test
  public void fallbackSearchPromotesNormalizedNameAboveFuzzyName() throws Exception {
    JSONArray result = searchAdTablesThroughFallback("C_Ordér");

    JSONObject normalized = result.getJSONObject(0);
    assertEquals(C_ORDER, normalized.getString("name"));
    assertEquals(SimSearch.MATCH_NORMALIZED, normalized.getString(MATCH_TYPE));
    assertFalse(normalized.getBoolean(EXACT_MATCH));
    assertEquals(SimSearch.MATCH_FUZZY, result.getJSONObject(1).getString(MATCH_TYPE));
  }

  private static JSONArray searchAdTablesThroughFallback(String term) throws Exception {
    OBContext.setOBContext(TestConstants.Users.ADMIN, TestConstants.Roles.SYS_ADMIN,
        TestConstants.Clients.SYSTEM, TestConstants.Orgs.MAIN);
    // Supply the two standard dictionary rows in reverse name order to exercise ranking.
    String clause = " as p where p.name in ('Order', 'OrderLine')"
        + " and etcotp_sim_search(:tableName, p.id, :searchTerm) > :minPct order by p.name desc";
    JSONArray result = SimSearch.searchEntities(clause, term, 2, 0, Table.class, AD_TABLE);
    assertEquals(2, result.length());
    return result;
  }

  /**
   * ETP-6364: with the opt-in foldAccents, accents are folded on both sides of every score, so an accent-only difference scores
   * as the unaccented text ("Cérveza" is "Cerveza", "Água" is "Agua") and passes the strict gate.
   * The fold uses only the two constants of the match type, binds the term, and leaves "ñ" alone.
   */
  @Test
  public void scoresFoldAccentsOnBothSidesAndKeepTheTermBound() {
    String plain = SimSearch.buildIndexedSql("m_product", "m_product_id", Arrays.asList("name"),
        false, false, true, true);
    assertFalse("the default never folds (the upper(col) indexes keep serving it)",
        plain.contains("translate(t.name") || plain.contains("translate(:term"));
    assertTrue(plain.contains("upper(t.name) % upper(:term)"));
    String sql = SimSearch.buildIndexedSql("m_product", "m_product_id", Arrays.asList("name"),
        false, false, true, true, true);
    assertFalse("no unfolded trigram comparison may remain",
        sql.contains("similarity(upper(t.name)") || sql.contains("upper(:term) <%")
            || sql.contains("upper(t.name) %"));
    assertEquals(SimSearch.foldedUpper("t.name").replace("t.name", ":term"), FOLDED_TERM);
    assertTrue(FOLDED_TERM.contains("translate(:term, '" + SimSearch.ACCENTED + "', '"
        + SimSearch.UNACCENTED + "')"));
    assertFalse("n-tilde stays a different letter", SimSearch.ACCENTED.contains("ñ"));
    assertTrue(sql.contains("> :minPct"));
  }

  /**
   * Repro (ETP-6364): the term "C_Órder" differs from the table name "C_Order" only by an accent.
   * Before the fold its whole-string and containment scores were below 100 and under the 50 gate;
   * now it scores 100 on both, ranks "normalized" first, and passes the strict gate.
   */
  @Test
  public void accentOnlyDifferenceScoresAsTheUnaccentedText() throws Exception {
    JSONObject first = searchAdTable("C_Órder", true).getJSONObject(0);
    assertEquals(C_ORDER, first.getString("name"));
    assertEquals(FULL_PERCENT, first.getString(SIMILARITY_PERCENT));
    assertEquals(FULL_PERCENT, first.getString(TEXT_SIMILARITY_PERCENT));
    assertEquals(SimSearch.MATCH_NORMALIZED, first.getString(MATCH_TYPE));
    assertFalse(first.getBoolean(EXACT_MATCH));
  }

  /** Repro (ETP-6364): the strict {@code > 50} gate no longer drops an accent-only difference. */
  @Test
  public void accentOnlyDifferencePassesTheStrictGate() throws Exception {
    OBContext.setOBContext(TestConstants.Users.ADMIN, TestConstants.Roles.SYS_ADMIN,
        TestConstants.Clients.SYSTEM, TestConstants.Orgs.MAIN);
    Entity entity = ModelProvider.getInstance().getEntity("ADTable");
    List<String> names = new ArrayList<>();
    JSONArray result = SimSearch.searchEntitiesIndexed(entity, SimSearch.identifierColumns(entity),
        "C_Órder", 10, 50, true);
    for (int i = 0; i < result.length(); i++) {
      names.add(result.getJSONObject(i).getString("name"));
    }
    assertTrue(names.toString(), names.contains(C_ORDER));
  }

  /**
   * ETP-6364: the default SQL (no flag) is the exact pre-change plain {@code upper(col)} form, with
   * and without the explicit {@code false}; one column and several columns.
   */
  @Test
  public void defaultSqlIsTheUnchangedPlainUpperForm() {
    for (List<String> columns : Arrays.asList(Arrays.asList("name"), Arrays.asList("name", "value"))) {
      String implicit = SimSearch.buildIndexedSql("m_product", "m_product_id", columns, true, true,
          true, true);
      String explicit = SimSearch.buildIndexedSql("m_product", "m_product_id", columns, true, true,
          true, true, false);
      assertEquals(implicit, explicit);
      for (String col : columns) {
        assertTrue(implicit.contains("similarity(upper(t." + col + "), upper(:term))"));
        assertTrue(implicit.contains("word_similarity(upper(:term), upper(t." + col + "))"));
        assertTrue(implicit.contains("upper(t." + col + ") % upper(:term)"));
        assertTrue(implicit.contains("upper(:term) <% upper(t." + col + ")"));
      }
      assertTrue(implicit.contains("greatest(similarity(upper(t.name), upper(:term)), "
          + "word_similarity(upper(:term), upper(t.name))"));
      String folded = SimSearch.buildIndexedSql("m_product", "m_product_id", columns, true, true,
          true, true, true);
      assertFalse("the flag changes the SQL", implicit.equals(folded));
      assertTrue(folded.contains(SimSearch.foldedUpper("t.name")));
    }
    // without operators the prefilter is absent in both forms; the flag still only folds the scores
    assertFalse(SimSearch.buildIndexedSql("m_product", "m_product_id", Arrays.asList("name"), true,
        true, true, false, true).contains(" % "));
  }

  private static String webhookAnswer(String foldAccentsParam) {
    OBContext.setOBContext(TestConstants.Users.ADMIN, TestConstants.Roles.SYS_ADMIN,
        TestConstants.Clients.SYSTEM, TestConstants.Orgs.MAIN);
    Map<String, String> params = new HashMap<>();
    params.put("items", "[\"C_Órder\"]");
    params.put("entityName", "ADTable");
    params.put("qtyResults", "10");
    params.put("minSimPercent", "50");
    if (foldAccentsParam != null) {
      params.put("foldAccents", foldAccentsParam);
    }
    Map<String, String> response = new HashMap<>();
    new SimSearch().get(params, response);
    assertFalse(response.toString(), response.containsKey("error"));
    return response.toString();
  }

  /** ETP-6364: the webhook parameter {@code foldAccents} is opt-in: absent, "false" and garbage do not fold. */
  @Test
  public void webhookFoldAccentsParameterIsOptIn() {
    assertTrue(webhookAnswer("true").contains(C_ORDER));
    assertTrue(webhookAnswer("TRUE").contains(C_ORDER));
    assertFalse("absent: no folding", webhookAnswer(null).contains("\"" + C_ORDER + "\""));
    assertFalse("false: no folding", webhookAnswer("false").contains("\"" + C_ORDER + "\""));
    assertFalse("garbage: no folding", webhookAnswer("yes").contains("\"" + C_ORDER + "\""));
  }

  /** ETP-6364: the search without the flag (every existing caller) never folds: an accent-only difference stays under the gate. */
  @Test
  public void searchWithoutTheFlagDoesNotFoldAccents() throws Exception {
    OBContext.setOBContext(TestConstants.Users.ADMIN, TestConstants.Roles.SYS_ADMIN,
        TestConstants.Clients.SYSTEM, TestConstants.Orgs.MAIN);
    Entity entity = ModelProvider.getInstance().getEntity("ADTable");
    List<String> columns = SimSearch.identifierColumns(entity);
    for (JSONArray result : Arrays.asList(
        SimSearch.searchEntitiesIndexed(entity, columns, "C_Órder", 10, 50),
        SimSearch.searchEntitiesIndexed(entity, columns, "C_Órder", 10, 50, false))) {
      for (int i = 0; i < result.length(); i++) {
        assertFalse(result.toString(), C_ORDER.equals(result.getJSONObject(i).getString("name")));
      }
    }
  }

  /** The Java twin used by the non-indexed path classifies like the SQL one. */
  @Test
  public void matchTypeClassifiesExactNormalizedAndFuzzy() {
    assertEquals(SimSearch.MATCH_EXACT, SimSearch.matchType(METER, "\t meter "));
    assertEquals(SimSearch.MATCH_EXACT, SimSearch.matchType("IVA  Normal", "iva normal"));
    assertEquals(SimSearch.MATCH_NORMALIZED, SimSearch.matchType("Arnés Ç", "ARNES c"));
    assertEquals(SimSearch.MATCH_FUZZY, SimSearch.matchType(METER, "Meters"));
    assertEquals(SimSearch.MATCH_FUZZY, SimSearch.matchType("Cubic Meter", METER));
    // ñ is a different letter, not an accented n
    assertEquals(SimSearch.MATCH_FUZZY, SimSearch.matchType("Año", "Ano"));
  }

  private static JSONArray searchAdTable(String term) throws Exception {
    return searchAdTable(term, false);
  }

  private static JSONArray searchAdTable(String term, boolean foldAccents) throws Exception {
    OBContext.setOBContext(TestConstants.Users.ADMIN, TestConstants.Roles.SYS_ADMIN,
        TestConstants.Clients.SYSTEM, TestConstants.Orgs.MAIN);
    Entity entity = ModelProvider.getInstance().getEntity("ADTable");
    JSONArray result = SimSearch.searchEntitiesIndexed(entity, SimSearch.identifierColumns(entity), term, 10, 0, foldAccents);
    assertTrue(result.length() > 0);
    return result;
  }

  /**
   * mapIndexedRows adds text_similarity_percent, exact_match and match_type only when the row
   * carries the extra columns, so a caller that still builds three-column rows gets the original
   * shape.
   */
  @Test
  public void mapIndexedRowsAddsTextSimilarityExactMatchAndMatchType() throws Exception {
    List<Object[]> rows = Arrays.asList(
        new Object[] { "id1", METER, new BigDecimal("100"), new BigDecimal("100"), Boolean.TRUE, 2 },
        new Object[] { "id2", "Cubic Meter", new BigDecimal("100"), "50.0", "f", 0 },
        new Object[] { "id3", "Arnes", new BigDecimal("80"), "80.0", "f", "1" },
        new Object[] { "id4", "Legacy", new BigDecimal("42.5") });

    JSONArray result = SimSearch.mapIndexedRows(rows);

    JSONObject exact = result.getJSONObject(0);
    assertEquals(FULL_PERCENT, exact.getString(SIMILARITY_PERCENT));
    assertEquals(FULL_PERCENT, exact.getString(TEXT_SIMILARITY_PERCENT));
    assertTrue(exact.getBoolean(EXACT_MATCH));
    assertEquals(SimSearch.MATCH_EXACT, exact.getString(MATCH_TYPE));

    JSONObject contained = result.getJSONObject(1);
    assertEquals(FULL_PERCENT, contained.getString(SIMILARITY_PERCENT));
    assertEquals("50.0000%", contained.getString(TEXT_SIMILARITY_PERCENT));
    assertFalse(contained.getBoolean(EXACT_MATCH));
    assertEquals(SimSearch.MATCH_FUZZY, contained.getString(MATCH_TYPE));

    assertEquals(SimSearch.MATCH_NORMALIZED, result.getJSONObject(2).getString(MATCH_TYPE));

    JSONObject legacy = result.getJSONObject(3);
    assertFalse(legacy.has(TEXT_SIMILARITY_PERCENT));
    assertFalse(legacy.has(EXACT_MATCH));
    assertFalse(legacy.has(MATCH_TYPE));
  }

  /**
   * Covers mapIndexedRows branches: BigDecimal score, null score (defaults to zero),
   * non-BigDecimal score (parsed from toString), and null identifier (mapped to empty string).
   */
  @Test
  public void mapIndexedRowsBranches() throws Exception {
    List<Object[]> rows = Arrays.asList(
        new Object[] { "id1", "Name One", new BigDecimal("42.5") },
        new Object[] { "id2", null, null },
        new Object[] { "id3", "Name Three", "17.25" });

    JSONArray result = SimSearch.mapIndexedRows(rows);
    assertEquals(3, result.length());

    JSONObject r0 = result.getJSONObject(0);
    assertEquals("id1", r0.getString("id"));
    assertEquals("Name One", r0.getString("name"));
    assertTrue(r0.getString(SIMILARITY_PERCENT).endsWith("%"));

    JSONObject r1 = result.getJSONObject(1);
    assertEquals("", r1.getString("name"));
    assertTrue(r1.getString(SIMILARITY_PERCENT).startsWith("0"));

    JSONObject r2 = result.getJSONObject(2);
    assertTrue(r2.getString(SIMILARITY_PERCENT).contains("17.25"));
  }

  /**
   * Verifies identifierColumns filters out non-String identifier properties and returns at
   * least one lowercase column for ADTable.
   */
  @Test
  public void identifierColumnsForADTable() {
    Entity entity = ModelProvider.getInstance().getEntity("ADTable");
    List<String> cols = SimSearch.identifierColumns(entity);
    assertNotNull(cols);
    assertFalse(cols.isEmpty());
    for (String c : cols) {
      assertEquals(c, c.toLowerCase());
    }
  }

  /**
   * calcSimilarityPercent should return a non-null BigDecimal with 4 decimal scale for a real
   * row id and for a missing one (the function returns 0/null which the code maps to ZERO).
   */
  @Test
  public void calcSimilarityPercentBranches() {
    OBContext.setAdminMode(true);
    try {
      Table table = (Table) OBDal.getInstance().createQuery(Table.class, "").setMaxResult(1).uniqueResult();
      assertNotNull(table);
      BigDecimal real = SimSearch.calcSimilarityPercent(table.getId(), table.getName(), AD_TABLE);
      assertNotNull(real);
      assertEquals(4, real.scale());

      BigDecimal missing = SimSearch.calcSimilarityPercent("00000000000000000000000000000000",
          "x", AD_TABLE);
      assertNotNull(missing);
      assertEquals(4, missing.scale());
    } finally {
      OBContext.restorePreviousMode();
    }
  }

  /**
   * Exercises applyTrgmThresholds — sets the pg_trgm thresholds on the current session.
   */
  @Test
  public void applyTrgmThresholdsRuns() {
    Session session = OBDal.getInstance().getSession();
    SimSearch.applyTrgmThresholds(session, 50);
  }

  /**
   * lookupTrgmIndex must execute the pg_indexes lookup and return a Boolean without crashing,
   * regardless of whether the index actually exists in the test DB.
   */
  @Test
  public void lookupTrgmIndexRuns() {
    Session session = OBDal.getInstance().getSession();
    SimSearch.lookupTrgmIndex(session, AD_TABLE, "name");
  }

  /**
   * allColumnsHaveTrgmIndex short-circuits to false on the first column without an index. Pass
   * an empty list to force the all-pass branch (returns true vacuously).
   */
  @Test
  public void allColumnsHaveTrgmIndexEmptyList() {
    Session session = OBDal.getInstance().getSession();
    assertTrue(SimSearch.allColumnsHaveTrgmIndex(session, AD_TABLE, Collections.emptyList()));
  }

  /**
   * searchEntitiesIndexed must short-circuit to an empty JSONArray when the table name fails the
   * SAFE_IDENTIFIER whitelist (line 235-237 branch).
   */
  @Test
  public void searchEntitiesIndexedRejectsUnsafeTableName() throws Exception {
    Entity entity = new Entity();
    entity.setTableName("bad-name; drop table");
    JSONArray empty = SimSearch.searchEntitiesIndexed(entity, Arrays.asList("name"), "x", 1, 30);
    assertNotNull(empty);
    assertEquals(0, empty.length());
  }
}
