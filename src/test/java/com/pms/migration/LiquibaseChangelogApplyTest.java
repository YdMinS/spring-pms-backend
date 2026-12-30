package com.pms.migration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Regression guard (§7) for the Liquibase master changelog — APPLICABILITY check.
 *
 * Boots the full context against an EMPTY unique H2 (MODE=MySQL) with:
 *   - spring.liquibase.enabled = true       -> the master changelog is applied
 *   - spring.jpa.hibernate.ddl-auto = none  -> Hibernate touches nothing; only Liquibase builds the schema
 *
 * A successful context boot proves the changelog (baseline + future changesets) applies cleanly to a
 * blank DB with no SQL errors — catching baseline/changeset regressions early in CI.
 *
 * This is deliberately ddl-auto=none, NOT validate: entity<->baseline fidelity (§8-6) was verified against
 * this same Hibernate-derived baseline and is documented in DECISIONS. The two large-text columns
 * (products.description, coupang_order_line.raw) legitimately diverge H2(VARCHAR/CLOB) vs MySQL(TEXT/JSON), so a
 * portable CLOB baseline cannot pass H2 validate on those columns — hence apply-check here.
 *
 * Base config keeps liquibase disabled (create-drop everywhere else), so this test overrides it locally.
 * Depends on 01's removal of schema.sql (a stray schema.sql would collide with the Liquibase-created tables).
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.liquibase.enabled=true",
        "spring.jpa.hibernate.ddl-auto=none"
})
class LiquibaseChangelogApplyTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void changelogAppliesToEmptyDatabase() {
        // Context boot already proved clean apply. Assert Liquibase recorded the baseline changesets...
        Integer applied = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG", Integer.class);
        assertThat(applied).isNotNull().isGreaterThanOrEqualTo(1);

        // ...and that baseline tables actually materialized (querying proves existence).
        // ⚠️ order_item is gone (changeset 068) — the order tables are asserted in orderModelApplied().
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM seller", Integer.class)).isZero();

        // changeset 008: thumbnail_asset table + its columns materialized (a successful count proves both).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM thumbnail_asset WHERE storage_key IS NULL AND content_type IS NULL",
                Integer.class)).isZero();

        // changeset 009: master_product + margin_policy tables + product_listing.master_product_id column
        // materialized (a successful count proves the structural changesets; dbms:mysql backfill is skipped).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM master_product WHERE name IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM margin_policy WHERE margin_rate IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing WHERE master_product_id IS NULL", Integer.class)).isZero();

        // changeset 011: generated_product_data table + its columns materialized (a successful count proves both).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM generated_product_data WHERE thumbnail_url IS NULL AND detail_html IS NULL",
                Integer.class)).isZero();

        // changeset 012: product_listing.status column materialized (a successful count proves it)...
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing WHERE status IS NULL", Integer.class)).isZero();
        // ...and platform_product_id relaxed to nullable (DRAFT cells carry no market id).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PRODUCT_LISTING' AND COLUMN_NAME = 'PLATFORM_PRODUCT_ID'",
                String.class)).isEqualTo("YES");

        // changeset 013: product_listing_option.approval_status + seller_product_item_id materialized
        // (a successful count over both columns proves they exist).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing_option "
                        + "WHERE approval_status IS NULL AND seller_product_item_id IS NULL",
                Integer.class)).isZero();

        // changeset 014: product_listing.needs_market_sync materialized (a successful count proves it).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing WHERE needs_market_sync IS NULL", Integer.class)).isZero();

        // changeset 015: detail_template + master_product_image tables + their columns materialized
        // (a successful count over the columns proves both tables and their structure).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM detail_template WHERE name IS NULL AND blocks IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM master_product_image "
                        + "WHERE zone_id IS NULL AND sort_order IS NULL AND image_url IS NULL",
                Integer.class)).isZero();

        // changeset 016: generated_product_data.source materialized (a successful count proves it).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM generated_product_data WHERE source IS NULL", Integer.class)).isZero();

        // changeset 017: product_listing.field_values materialized (a successful count proves it).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing WHERE field_values IS NULL", Integer.class)).isZero();

        // changeset 020: marketplace_account.thumbnail_template_id + detail_template_id materialized
        // (a successful count over both columns proves they exist).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM marketplace_account "
                        + "WHERE thumbnail_template_id IS NULL AND detail_template_id IS NULL",
                Integer.class)).isZero();

        // changeset 021: generated_product_data.thumbnail_source materialized (a successful count proves it).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM generated_product_data WHERE thumbnail_source IS NULL",
                Integer.class)).isZero();

        // changeset 022: master_product.detail_source dropped (INFORMATION_SCHEMA no longer lists the column).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'MASTER_PRODUCT' AND COLUMN_NAME = 'DETAIL_SOURCE'",
                Integer.class)).isZero();

        // changeset 023: master_product.tags + product_listing.tags columns + product_listing_tag_revision
        // table materialized (a successful count over each proves both columns and the table).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM master_product WHERE tags IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing WHERE tags IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing_tag_revision WHERE tags IS NULL", Integer.class)).isZero();

        // changeset 024: master_image_zone_assignment table + columns materialized (a successful count proves it)...
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM master_image_zone_assignment "
                        + "WHERE master_product_image_id IS NULL AND zone_id IS NULL AND sort_order IS NULL",
                Integer.class)).isZero();
        // ...and master_product_image.zone_id relaxed to nullable (pool asset; mapping owns zone membership).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'MASTER_PRODUCT_IMAGE' AND COLUMN_NAME = 'ZONE_ID'",
                String.class)).isEqualTo("YES");

        // changeset 025: product_image table + columns materialized (a successful count proves it).
        // The backfill inserts nothing on the empty apply-check DB (no products).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_image "
                        + "WHERE product_id IS NULL AND sort_order IS NULL AND image_url IS NULL",
                Integer.class)).isZero();

        // changeset 027: processing_preset table + columns materialized (a successful count proves it)...
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM processing_preset WHERE name IS NULL AND operations IS NULL",
                Integer.class)).isZero();
        // ...and detail_template.image_processing_preset_id column materialized (the seeder committed a
        // default detail_template row, so assert the column exists via INFORMATION_SCHEMA rather than a
        // null count).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'DETAIL_TEMPLATE' AND COLUMN_NAME = 'IMAGE_PROCESSING_PRESET_ID'",
                Integer.class)).isEqualTo(1);

        // changeset 028: product_listing_option.active materialized (a successful count proves it; the empty
        // apply-check DB has no options, so the NOT-NULL backfill leaves nothing null).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing_option WHERE active IS NULL", Integer.class)).isZero();

        // changeset 030: coupang_fee_reference table + columns materialized. The CoupangFeeReferenceSeeder
        // (a startup ApplicationRunner, not the changeset) populates it, so assert the seeded row count.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM coupang_fee_reference", Integer.class)).isEqualTo(125);

        // changeset 031: master_product.category_attributes + category_notices materialized
        // (a successful count over both columns proves they exist).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM master_product "
                        + "WHERE category_attributes IS NULL AND category_notices IS NULL",
                Integer.class)).isZero();

        // changeset 032: platform_category table + its columns materialized (a successful count over the
        // columns proves the table + code/commission structure)...
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM platform_category "
                        + "WHERE platform IS NULL AND name IS NULL AND code IS NULL "
                        + "AND parent_id IS NULL AND commission_rate IS NULL",
                Integer.class)).isZero();
        // ...and category_mapping.platform_category_id_fk (the FK promotion column) materialized.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM category_mapping WHERE platform_category_id_fk IS NULL",
                Integer.class)).isZero();

        // changeset 034: master_product_option.category_attributes + category_notices materialized
        // (a successful count over both columns proves they exist; per-option meta override, 59).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM master_product_option "
                        + "WHERE category_attributes IS NULL AND category_notices IS NULL",
                Integer.class)).isZero();

        // changeset 037: option_check_suffix_enabled + option_check_suffix materialized on all 3 tables (a
        // successful count over both columns proves they exist; nullable = inherit, 69).
        for (String table : new String[]{"seller", "marketplace_account", "master_product"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table
                            + " WHERE option_check_suffix_enabled IS NULL AND option_check_suffix IS NULL",
                    Integer.class))
                    .as("069 suffix columns present on %s", table)
                    .isZero();
        }

        // changeset 038 added marketplace_account.vendor_user_id (71), but changeset 065 moved the four
        // Coupang credential columns to coupang_account_credential (FEATURE_2609_26) → the column is gone
        // here. See coupangAccountCredentialApplied() for the post-065 state.

        // changeset 039: marketplace_shipping_config table + columns materialized (a successful count over the
        // key columns proves the table + outbound/return/delivery structure; 72).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM coupang_shipping_config "
                        + "WHERE outbound_shipping_place_code IS NULL AND return_center_code IS NULL "
                        + "AND remote_area_deliverable IS NULL",
                Integer.class)).isZero();

        // changeset 042: marketplace_shipping_config.extra_info_message materialized (a successful count proves it; 75).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM coupang_shipping_config WHERE extra_info_message IS NULL",
                Integer.class)).isZero();

        // changeset 043: shipping_override materialized on master_product + product_listing (75; a successful
        // count over each proves the column exists).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM master_product WHERE shipping_override IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing WHERE shipping_override IS NULL", Integer.class)).isZero();

        // changeset 044: master_product.category_notice_group materialized (91; a successful count proves it).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM master_product WHERE category_notice_group IS NULL", Integer.class)).isZero();

        // changeset 045: the FREE-shipping backfill applied (96 ⑧). No seeded rows here, so what this asserts
        // is that the two conditional UPDATEs ran without error and left no FREE row with a null charge.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM coupang_shipping_config "
                        + "WHERE delivery_charge_type = 'FREE' "
                        + "AND (delivery_charge IS NULL OR free_ship_over_amount IS NULL)",
                Integer.class)).isZero();

        // changeset 046: the products columns were renamed (98). A successful count over all five new
        // names proves they exist...
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM products "
                        + "WHERE net_content IS NULL AND net_content_unit IS NULL "
                        + "AND package_height IS NULL AND package_length IS NULL AND package_width IS NULL",
                Integer.class)).isZero();
        // ...and the old names are gone (a rename, not an additive copy).
        assertThatThrownBy(() -> jdbcTemplate.queryForObject("SELECT weight FROM products", String.class))
                .as("old products.weight column dropped by the rename")
                .isInstanceOf(DataAccessException.class);

        // changeset 047: the audit columns exist on both listing tables (104 Step 1). A successful count over
        // all four new names proves it; they are nullable, so no backfilled value is asserted.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing "
                        + "WHERE created_date IS NULL AND modified_date IS NULL",
                Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing_option "
                        + "WHERE created_date IS NULL AND modified_date IS NULL",
                Integer.class)).isZero();

        // changeset 048: the web-font columns exist on font_asset (105). Both are nullable, so a successful
        // count over the two new names is what proves they were added.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM font_asset WHERE web_stack IS NULL AND web_url IS NULL",
                Integer.class)).isNotNull();

        // changeset 049: stock_quantity exists on both option tables (102). Nullable with no backfill on
        // purpose — NULL means "unset/inherit" — so a successful count over the new name is the proof.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM master_product_option WHERE stock_quantity IS NULL",
                Integer.class)).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing_option WHERE stock_quantity IS NULL",
                Integer.class)).isNotNull();

        // changeset 050: detail_image_group materialized with all its columns (FEATURE_2609_03). The
        // table starts empty — the catalog is backfilled by DetailImageGroupSeeder at startup, not here.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM detail_image_group "
                        + "WHERE tenant_id IS NULL AND code IS NULL AND name IS NULL AND sort_order IS NULL",
                Integer.class)).isZero();

        // changeset 051: the five sync-status columns exist on marketplace_account (FEATURE_2609_02).
        // All nullable with no backfill on purpose — NULL means "never synced yet" — so a successful
        // count over the new names is what proves they were added.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM marketplace_account "
                        + "WHERE last_sync_status IS NULL AND last_sync_at IS NULL "
                        + "AND last_order_sync_at IS NULL AND last_cancel_sync_at IS NULL "
                        + "AND last_sync_error IS NULL",
                Integer.class)).isNotNull();

        // changeset 052: the two customer-name columns (FEATURE_2609_06). They moved to the order header
        // with 066 (order_item is dropped by 068), so the assertion follows them to `orders`.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders "
                        + "WHERE orderer_name IS NULL AND receiver_name IS NULL",
                Integer.class)).isNotNull();
    }

    @Test
    void orderClaimApplied() {
        // changeset 053: order_claim table + its columns materialized (FEATURE_2609_18).
        // The table starts empty — rows are written only by the return sync's claim ingest.
        // A successful count over the new column names is what proves the table was created.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_claim "
                        + "WHERE tenant_id IS NULL AND marketplace_account_id IS NULL "
                        + "AND claim_type IS NULL AND external_claim_id IS NULL "
                        + "AND external_item_id IS NULL AND order_line_id IS NULL "
                        + "AND order_item_match_attempts IS NULL AND status IS NULL "
                        + "AND platform_status IS NULL AND received_at IS NULL AND synced_at IS NULL",
                Integer.class)).isZero();
    }

    @Test
    void listingOptionPriceSourceApplied() {
        // changeset 054: price_source exists on product_listing_option and defaults to AUTO (FEATURE_2609_19).
        // NOT NULL with defaultValue AUTO, so the query below proves both the column and that pre-existing
        // rows would read as calculated prices (which is exactly today's behaviour).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing_option WHERE price_source <> 'AUTO'",
                Integer.class)).isZero();
    }

    @Test
    void orderClaimTypeUniqueApplied() {
        // changeset 056: the upsert key now carries claim_type (FEATURE_2609_18 D24).
        // The old constraint must be GONE, not merely shadowed — while it stands, an exchange whose
        // exchangeId equals an existing receiptId still collides with the return row.
        List<String> constraints = jdbcTemplate.queryForList(
                "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE TABLE_NAME = 'ORDER_CLAIM'", String.class);

        assertThat(constraints)
                .contains("UQ_ORDERCLAIM_ACCOUNT_TYPE_CLAIM_ITEM")
                .doesNotContain("UQ_ORDERCLAIM_ACCOUNT_CLAIM_ITEM");
    }

    @Test
    void claimSyncColumnApplied() {
        // changeset 055: last_claim_sync_at exists on marketplace_account (FEATURE_2609_18 D6·D18).
        // Nullable with no backfill on purpose — NULL means "never completed a claim run", which makes the
        // first run fall back to the cancel-sync-days window — so a successful count proves it was added.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM marketplace_account WHERE last_claim_sync_at IS NULL",
                Integer.class)).isNotNull();
    }

    @Test
    void listingDetailTemplateApplied() {
        // changeset 057: product_listing.detail_template_id (nullable FK → detail_template, FEATURE_2609_20).
        // No backfill on purpose — every pre-existing row stays NULL, which IS the previous 2-tier behaviour
        // (account ?? tenant default), so the count below proves both the column and that nothing was filled.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing WHERE detail_template_id IS NOT NULL",
                Integer.class)).isZero();
    }

    @Test
    void orderClaimActionApplied() {
        // changeset 058: order_claim_action + its index (FEATURE_2609_21).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_claim_action WHERE succeeded IS NULL", Integer.class)).isZero();

        List<String> indexes = jdbcTemplate.queryForList(
                "SELECT INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES "
                        + "WHERE TABLE_NAME = 'ORDER_CLAIM_ACTION'", String.class);
        assertThat(indexes).contains("IDX_ORDERCLAIMACTION_CLAIM_ACTION_SUCCEEDED");

        // No UNIQUE on purpose: retrying a failed action must be able to pile up rows, so the
        // duplicate guard is a query over succeeded=true rows rather than a database constraint.
        List<String> constraints = jdbcTemplate.queryForList(
                "SELECT CONSTRAINT_TYPE FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE TABLE_NAME = 'ORDER_CLAIM_ACTION'", String.class);
        assertThat(constraints).doesNotContain("UNIQUE");

        // changeset 059: order_claim.collect_status added, nullable, with no backfill (existing rows
        // stay empty until the next exchange sync fills them - an empty value opens no action).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_claim WHERE collect_status IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'ORDER_CLAIM' AND COLUMN_NAME = 'COLLECT_STATUS'",
                String.class)).isEqualTo("YES");
    }

    @Test
    void listingOptionMasterLinkApplied() {
        // changeset 060: the master↔cell option link becomes an FK (2609_22/D1). The three new columns exist,
        // and the link column is nullable — NULL is the meaningful value "channel-only option" (D2).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing_option WHERE master_product_option_id IS NULL "
                        + "OR option_name_source IS NOT NULL OR category_attributes IS NULL "
                        + "OR category_notices IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PRODUCT_LISTING_OPTION' "
                        + "AND COLUMN_NAME = 'MASTER_PRODUCT_OPTION_ID'", String.class)).isEqualTo("YES");
        // option_name_source is NOT NULL with default AUTO (pre-existing rows are all AUTO, like price_source).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PRODUCT_LISTING_OPTION' "
                        + "AND COLUMN_NAME = 'OPTION_NAME_SOURCE'", String.class)).isEqualTo("NO");

        // 🔴 D22: the FK deletes NOTHING — deleting a master option must leave the cell row alive (Coupang
        // cannot remove an approved option, so the row becomes channel-only + inactive). CASCADE here would
        // silently delete live marketplace options.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT DELETE_RULE FROM INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS "
                        + "WHERE CONSTRAINT_NAME = 'FK_PLO_MASTER_OPTION'", String.class))
                .isEqualTo("SET NULL");
    }

    @Test
    void coupangAccountCredentialApplied() {
        // changeset 065: the credential table materialized with all its columns (FEATURE_2609_26).
        // The MySQL-only backfill is skipped on this empty H2 DB, so an empty count is what proves
        // the table + its structure exist.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM coupang_account_credential "
                        + "WHERE tenant_id IS NULL AND marketplace_account_id IS NULL "
                        + "AND vendor_id IS NULL AND vendor_user_id IS NULL "
                        + "AND access_key IS NULL AND secret_key IS NULL",
                Integer.class)).isZero();

        // 1:1 with the account — the UNIQUE is what keeps a second credential row out.
        List<String> constraints = jdbcTemplate.queryForList(
                "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE TABLE_NAME = 'COUPANG_ACCOUNT_CREDENTIAL'", String.class);
        assertThat(constraints).contains("UQ_COUPANG_CRED_ACCOUNT");

        // ...and the core lost the four Coupang columns (a rename-style move, not an additive copy).
        assertThatThrownBy(() -> jdbcTemplate.queryForObject(
                "SELECT vendor_id FROM marketplace_account", String.class))
                .as("marketplace_account.vendor_id dropped by 065")
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'MARKETPLACE_ACCOUNT' "
                        + "AND COLUMN_NAME IN ('VENDOR_USER_ID', 'ACCESS_KEY', 'SECRET_KEY')",
                Integer.class)).isZero();
    }

    @Test
    void orderModelApplied() {
        // changeset 066: the neutral order core (3 tables) + the Coupang extension materialized.
        // The MySQL-only backfills are skipped on this empty H2 DB, so an empty count is what proves
        // the tables + their structure exist (FEATURE_2609_26).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE tenant_id IS NULL AND marketplace_account_id IS NULL "
                        + "AND platform IS NULL AND external_order_id IS NULL AND ordered_at IS NULL "
                        + "AND orderer_name IS NULL AND receiver_name IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_shipment WHERE tenant_id IS NULL AND order_id IS NULL "
                        + "AND external_shipment_id IS NULL AND shipping_fee IS NULL AND remote_fee IS NULL "
                        + "AND tracking_available IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_line WHERE tenant_id IS NULL AND order_id IS NULL "
                        + "AND order_shipment_id IS NULL AND status IS NULL AND item_name IS NULL "
                        + "AND order_qty IS NULL AND cancel_qty IS NULL AND hold_qty IS NULL "
                        + "AND unit_price IS NULL AND line_amount IS NULL AND discount_amount IS NULL "
                        + "AND platform_discount_amount IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM coupang_order_line WHERE tenant_id IS NULL AND order_line_id IS NULL "
                        + "AND marketplace_account_id IS NULL AND shipment_box_id IS NULL "
                        + "AND order_id_raw IS NULL AND vendor_item_id IS NULL AND platform_status IS NULL "
                        + "AND raw IS NULL", Integer.class)).isZero();

        // tenant_id is NOT NULL on all four (PLAN D25 — the extension/child tables carry it too).
        for (String table : new String[]{"ORDERS", "ORDER_SHIPMENT", "ORDER_LINE", "COUPANG_ORDER_LINE"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                            + "WHERE TABLE_NAME = '" + table + "' AND COLUMN_NAME = 'TENANT_ID'", String.class))
                    .as("tenant_id NOT NULL on %s", table)
                    .isEqualTo("NO");
        }

        // 🔴 the line's natural key lives on the extension, not on the core (D3); the core order keeps
        // its own (account, orderId) uniqueness.
        List<String> coupangConstraints = jdbcTemplate.queryForList(
                "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE TABLE_NAME = 'COUPANG_ORDER_LINE'", String.class);
        assertThat(coupangConstraints).contains("UQ_COUPANG_ORDER_LINE", "UQ_COUPANG_ORDER_LINE_LINE");
        assertThat(jdbcTemplate.queryForList(
                "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS WHERE TABLE_NAME = 'ORDERS'",
                String.class)).contains("UQ_ORDERS_ACCOUNT_ORDER");
        assertThat(jdbcTemplate.queryForList(
                "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE TABLE_NAME = 'ORDER_SHIPMENT'", String.class)).contains("UQ_ORDER_SHIPMENT");

        // changeset 067: the four FK tables now carry order_line_id (a successful count proves the rename;
        // the old order_item_id column is gone with it).
        for (String table : new String[]{
                "order_claim", "customer_inquiry", "shopping_list_item", "order_cancel_action"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table + " WHERE order_line_id IS NULL", Integer.class))
                    .as("order_line_id present on %s", table)
                    .isZero();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = '"
                            + table.toUpperCase() + "' AND COLUMN_NAME = 'ORDER_ITEM_ID'", Integer.class))
                    .as("order_item_id gone from %s", table)
                    .isZero();
        }
        // 🔴 the claim backfill counter keeps its old column name on purpose (2609_18 runs on it unchanged).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'ORDER_CLAIM' "
                        + "AND COLUMN_NAME = 'ORDER_ITEM_MATCH_ATTEMPTS'", Integer.class)).isEqualTo(1);

        // changeset 068: order_item is dropped — querying it must fail.
        assertThatThrownBy(() -> jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_item", Integer.class))
                .isInstanceOf(DataAccessException.class);
    }

    /** changesets 077 + 078: purchase and stock both carry their own (product, seller) attribution. */
    @Test
    void purchaseAndStockSellerAxisApplied() {
        // 077: purchase_record gained product_id + seller_id (a successful count proves both columns).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM purchase_record WHERE product_id IS NULL AND seller_id IS NULL",
                Integer.class)).isZero();

        // 🔴 077-pr-drop-line-fk: the order-line link is gone for good (D3) — querying it must fail.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'PURCHASE_RECORD' "
                        + "AND COLUMN_NAME = 'SHOPPING_LIST_ITEM_ID'", Integer.class)).isZero();

        // 078: stock_movement gained seller_id (stock is not shared, D4). 122 relaxed it to NULLABLE — an undecided
        // intake row has no seller yet (FEATURE_2610_19 D105); see sellerStockLotDebtApplied.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stock_movement WHERE seller_id IS NULL", Integer.class)).isZero();
    }

    /** changeset 122: undecided sellers, lot sources, the debt / settlement / share split tables (FEATURE_2610_19). */
    @Test
    void sellerStockLotDebtApplied() {
        for (String table : new String[] {"STOCK_MOVEMENT", "PURCHASE_RECORD"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = '" + table + "' "
                            + "AND COLUMN_NAME = 'SELLER_ID'", String.class)).isEqualTo("YES");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = '" + table + "' "
                            + "AND COLUMN_NAME IN ('SOURCE_MOVEMENT_ID', 'PRICE_FILLED_AT')", Integer.class))
                    .isEqualTo(2);
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME IN "
                        + "('SELLER_DEBT', 'SELLER_SETTLEMENT', 'LOT_SHARE_USAGE')", Integer.class)).isEqualTo(3);
    }

    /** changeset 123: a receipt may wait for its photo, a purchase record may carry the found-stock mark (FEATURE_2611_01). */
    @Test
    void receiptLaterFoundStockApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'PURCHASE_RECEIPT' "
                        + "AND COLUMN_NAME = 'PHOTO_URL'", String.class)).isEqualTo("YES");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'PURCHASE_RECORD' "
                        + "AND COLUMN_NAME = 'FOUND_STOCK_AT'", Integer.class)).isEqualTo(1);
    }

    /** changeset 079: the order line carries its own option link, and both backfill dialects applied. */
    @Test
    void orderLineListingOptionApplied() {
        // The column exists (a successful count proves it) and stays NULLABLE — a NOT NULL here would
        // block order sync for every line whose option cannot be matched (D15).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_line WHERE product_listing_option_id IS NULL",
                Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'ORDER_LINE' "
                        + "AND COLUMN_NAME = 'PRODUCT_LISTING_OPTION_ID'", String.class)).isEqualTo("YES");

        // The H2 twin of the MySQL-only backfill really ran — without it this apply check would be
        // proving nothing about the statement that moves the data (the MySQL one is skipped here).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = "
                        + "'079-order-line-listing-option-backfill-h2'", Integer.class)).isEqualTo(1);
    }

    /** changeset 082: price history table exists with the NOT NULL previous price that keeps creation out. */
    @Test
    void priceChangeLogApplied() {
        // The table and its reference columns exist (a successful count proves them).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM price_change_log WHERE product_id IS NULL "
                        + "AND product_listing_option_id IS NULL AND purchase_record_id IS NULL",
                Integer.class)).isZero();

        // 🔴 old_price NOT NULL is the schema-level half of "a first price is not a change": a nullable
        // column would quietly re-open recording creations.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'PRICE_CHANGE_LOG' "
                        + "AND COLUMN_NAME = 'OLD_PRICE'", String.class)).isEqualTo("NO");

        // Deliberately absent: the channel of a selling-price row is joined at read time, never stored.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'PRICE_CHANGE_LOG' "
                        + "AND COLUMN_NAME IN ('PLATFORM', 'LISTING_ID', 'MASTER_PRODUCT_ID')",
                Integer.class)).isZero();
    }

    /** changeset 083·084: the settlement ledger applies and keeps the two nullable links it depends on. */
    @Test
    void settlementLedgerApplied() {
        // The three neutral tables and the mirror exist (a successful count proves them).
        for (String table : new String[]{
                "settlement_payout", "settlement_line", "settlement_adjustment", "coupang_settlement_line"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table, Integer.class))
                    .as("table %s created", table)
                    .isZero();
        }

        // 🔴 settlement_payout_id MUST stay nullable: prompt 01 loads lines with no payout at all, and a
        // NOT NULL here would make the revenue load impossible until prompt 02 ships (PLAN D5-2).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'SETTLEMENT_LINE' "
                        + "AND COLUMN_NAME = 'SETTLEMENT_PAYOUT_ID'", String.class)).isEqualTo("YES");
        // order_line_id nullable = UNMATCHED is a normal state, not a defect (PLAN D7).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'SETTLEMENT_LINE' "
                        + "AND COLUMN_NAME = 'ORDER_LINE_ID'", String.class)).isEqualTo("YES");

        // The per-channel sync anchors landed on the account (nullable, no backfill: NULL = never synced).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM marketplace_account WHERE last_settlement_sync_at IS NULL "
                        + "AND last_payout_sync_at IS NULL", Integer.class)).isZero();
    }

    /**
     * changeset 085: revenue_recognition_month must be VARCHAR, not CHAR.
     *
     * <p>083 created it as CHAR(7) while the entity maps a String of length 7, so Hibernate's schema
     * validation refused to start on MySQL ("found [char], but expecting [varchar(7)]"). CHAR was the
     * only such column in the whole changelog. Boot failure is the real regression this guards.
     */
    @Test
    void settlementPayoutMonthIsVarchar() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'SETTLEMENT_PAYOUT' "
                        + "AND COLUMN_NAME = 'REVENUE_RECOGNITION_MONTH'", String.class))
                .isEqualTo("CHARACTER VARYING");

        // The unique key that spans this column survived the type change.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE TABLE_NAME = 'SETTLEMENT_PAYOUT' AND CONSTRAINT_NAME = 'UQ_SETTLEMENT_PAYOUT'",
                Integer.class)).isEqualTo(1);
    }

    /**
     * changeset 086: 고정비 카탈로그 + 채널 연결 (FEATURE_2609_33).
     *
     * <p>🔴 두 테이블 모두 {@code tenant_id}·{@code created_date}·{@code modified_date} 가 있어야 한다 —
     * 엔티티가 {@code BaseEntity} 를 상속하므로 빠지면 {@code ddl-auto: validate} 가 dev 부팅을 죽인다.
     */
    @Test
    void channelFixedCostApplied() {
        for (String table : new String[]{"platform_fixed_cost", "marketplace_account_fixed_cost"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table + " WHERE tenant_id IS NULL "
                            + "OR created_date IS NULL OR modified_date IS NULL", Integer.class))
                    .as("tenant_id / audit columns present on %s", table)
                    .isZero();
        }

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE CONSTRAINT_NAME IN ('UK_PLATFORMFIXEDCOST_PLATFORM_NAME', "
                        + "'UK_MAFIXEDCOST_ACCOUNT_ITEM')", Integer.class)).isEqualTo(2);
    }

    /**
     * changeset 087: 택배사 코드 카탈로그 + 쿠팡 시드 (FEATURE_2609_37 / PLAN D1 · D10).
     *
     * <p>🔴 시드가 실제로 적재됐는지 확인하는 <b>유일한 자리</b>다(D12) — 다른 테스트는 Liquibase OFF 라
     * 카탈로그가 비어 있다. 표가 비면 전 건 400 이 나므로 행 수를 못 박는다.
     * <p>🔴 {@code tenant_id}·감사컬럼이 <b>없어야</b> 한다(D2) — 엔티티가 BaseEntity 를 상속하지 않아
     * 컬럼이 생기면 {@code ddl-auto: validate} 가 dev 부팅을 죽인다.
     */
    @Test
    void carrierCatalogApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM carrier_catalog WHERE platform = 'COUPANG'", Integer.class))
                .isEqualTo(198);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT name FROM carrier_catalog WHERE platform='COUPANG' AND code='CJGLS'", String.class))
                .isEqualTo("CJ대한통운");

        // display_order: 큐레이션 17개가 10~170, 나머지는 1000 이상 (D10-1).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM carrier_catalog WHERE platform='COUPANG' AND display_order <= 170",
                Integer.class)).isEqualTo(17);

        // 롯데 두 코드는 둘 다 살아 있어야 한다 (계정마다 매칭되는 쪽이 다르다).
        assertThat(jdbcTemplate.queryForList(
                "SELECT code FROM carrier_catalog WHERE platform='COUPANG' AND code IN ('HYUNDAI','LOTTEGLOBAL')",
                String.class)).containsExactlyInAnyOrder("HYUNDAI", "LOTTEGLOBAL");

        // tenant 없는 lookup — tenant_id / 감사컬럼이 없어야 한다.
        assertThat(jdbcTemplate.queryForList(
                "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'CARRIER_CATALOG'",
                String.class))
                .containsExactlyInAnyOrder("ID", "PLATFORM", "CODE", "NAME", "DISPLAY_ORDER");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE CONSTRAINT_NAME = 'UQ_CARRIER_CATALOG_PLATFORM_CODE'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void packageSizeColumnsApplied() {
        // changeset 088: a successful count proves the three columns exist
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM package WHERE width_cm IS NULL OR length_cm IS NULL OR height_cm IS NULL",
                Integer.class)).isZero();
        // and NOT NULL is really on: an insert without the sizes must fail
        assertThatThrownBy(() -> jdbcTemplate.execute(
                "INSERT INTO package (tenant_id, type, cost, is_default) "
                + "VALUES (1, 'X', 100, false)"))
                .isInstanceOf(DataAccessException.class);
    }

    /**
     * changeset 090: 실물 박스 층 (FEATURE_2609_40 / PLAN D1 · D2 · D7).
     *
     * <p>🔴 유일 제약 {@code (order_shipment_id, invoice_number)} 이 동기화 반복 실행의 유일한 방어선이다 —
     * 없으면 주문 동기화를 돌릴 때마다 같은 송장으로 박스가 새로 생긴다.
     */
    @Test
    void shipmentParcelApplied() {
        // 두 테이블 + 컬럼이 실존(성공하는 count 가 곧 증거).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM shipment_parcel WHERE invoice_number IS NULL AND parcel_seq IS NULL "
                        + "AND status IS NULL AND carrier_code IS NULL AND carrier_name IS NULL "
                        + "AND packed_at IS NULL AND packed_by IS NULL AND box_package_id IS NULL "
                        + "AND expected_box_cost IS NULL AND actual_box_cost IS NULL "
                        + "AND expected_delivery_cost IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM shipment_parcel_item "
                        + "WHERE shipment_parcel_id IS NULL AND order_line_id IS NULL "
                        + "AND product_id IS NULL AND quantity IS NULL", Integer.class)).isZero();

        // 🔴 유일 제약이 실제로 붙어 있는가(D7).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE CONSTRAINT_NAME = 'UQ_SHIPMENT_PARCEL_INVOICE'", Integer.class))
                .isEqualTo(1);

        // 택배사 코드는 못 찾을 수 있다(D6) → nullable 이어야 송장번호만이라도 저장된다.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'SHIPMENT_PARCEL' AND COLUMN_NAME = 'CARRIER_CODE'",
                String.class)).isEqualTo("YES");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '090-shipment-parcel'",
                Integer.class)).isEqualTo(1);
    }

    /**
     * changeset 091: 상자 유형·이미지 + 상자 기억표 (FEATURE_2609_40 / PLAN D20 · D21 · D22).
     *
     * <p>🔴 기존 상자는 전부 {@code PURCHASED} 여야 한다 — 이 기능 전의 상자는 전부 구매한 것이고,
     * 하나라도 {@code RECYCLED} 로 남으면 원가 0 짜리 상자가 판매가 계산 목록에 섞인다.</p>
     */
    @Test
    void boxKindAndRecipeApplied() {
        // 컬럼 2개가 실존하고, 백필이 남긴 값이 PURCHASED 뿐이다(빈 DB 라 행은 없지만 제약은 검증된다).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM package WHERE box_kind <> 'PURCHASED' OR image_url IS NOT NULL",
                Integer.class)).isZero();

        // box_kind 는 NOT NULL 이어야 한다(유형 없는 상자는 어느 목록에 속하는지 알 수 없다).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PACKAGE' AND COLUMN_NAME = 'BOX_KIND'",
                String.class)).isEqualTo("NO");
        // 사진은 없는 것이 정상이다(치수로 도형을 그린다, D26).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PACKAGE' AND COLUMN_NAME = 'IMAGE_URL'",
                String.class)).isEqualTo("YES");

        // 기억표 테이블 + 컬럼(성공하는 count 가 곧 증거).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM box_recipe WHERE recipe_key IS NULL AND package_id IS NULL "
                        + "AND use_count IS NULL AND last_used_at IS NULL", Integer.class)).isZero();

        // 🔴 같은 조합 × 같은 상자는 한 행뿐이다(remember 가 +1 하는 자리).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE CONSTRAINT_NAME = 'UQ_BOX_RECIPE_KEY_PACKAGE'", Integer.class))
                .isEqualTo(1);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '091-box-kind-recipe'",
                Integer.class)).isEqualTo(1);
    }

    /**
     * changeset 092: 채널 카테고리의 고시 품목군 (FEATURE_2609_45 / D12).
     *
     * <p>nullable 이어야 한다 — {@code null} = 마스터의 품목군을 따른다(기존 셀 전부가 여기 해당).</p>
     */
    @Test
    void listingCategoryNoticeGroupApplied() {
        // 컬럼이 실존한다(성공하는 count 가 곧 증거). 빈 DB 라 행은 없다.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing WHERE category_notice_group IS NOT NULL",
                Integer.class)).isZero();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PRODUCT_LISTING' AND COLUMN_NAME = 'CATEGORY_NOTICE_GROUP'",
                String.class)).isEqualTo("YES");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '092-listing-category-notice-group'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void tenantDimensionApplied() {
        // changeset 002: tenant table created + seeded with the default tenant (id=1).
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tenant", Integer.class)).isEqualTo(1);

        // tenant_id column exists on every tenant-owned table (a successful count proves the column).
        // No rows yet, but WHERE tenant_id IS NULL also proves backfill left nothing null.
        for (String table : new String[]{
                "products", "seller", "product_listing", "marketplace_account", "member",
                "order_line", "shopping_list_item", "purchase_record", "carrier_rate", "package"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table + " WHERE tenant_id IS NULL", Integer.class))
                    .as("tenant_id column present and non-null on %s", table)
                    .isZero();
        }
    }

    /**
     * changeset 089: 최소 마진 기준값 2컬럼 + 마켓 실가격 2컬럼 (FEATURE_2609_39 / PLAN D4·D5).
     *
     * <p>🔴 네 컬럼 모두 <b>nullable</b> 이어야 한다. {@code min_margin_*} 의 NULL 은 「그 조건 미사용」이고,
     * {@code market_price} 의 NULL 은 「마켓 가격을 알 수 없음」이다 — NOT NULL + 기본값을 주면 기존 전 행이
     * 없는 기준으로 경보되거나(전자) 「아직 안 밀림」으로 쌓인다(후자).</p>
     *
     * <p>⚠️ 백필({@code platform_option_id IS NOT NULL} 인 행만 {@code market_price = selling_price})은 이
     * 빈 DB 에서는 손댈 행이 없다 — 여기서 확인할 수 있는 것은 <b>update 가 오류 없이 적용됐다는 것</b>(부팅
     * 성공 + DATABASECHANGELOG 기록)과 그 불변식이다. 실제 데이터 백필 결과는 dev 적용 시 확인한다.</p>
     */
    @Test
    void marginThresholdAndMarketPriceApplied() {
        // 네 컬럼 모두 실존(성공하는 count 가 곧 증거).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM margin_policy "
                        + "WHERE min_margin_amount IS NULL AND min_margin_rate IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing_option "
                        + "WHERE market_price IS NULL AND market_price_at IS NULL", Integer.class)).isZero();

        // NULL = 미사용 / 알 수 없음 → nullable 이 아니면 의미가 성립하지 않는다.
        for (String[] column : new String[][]{
                {"MARGIN_POLICY", "MIN_MARGIN_AMOUNT"}, {"MARGIN_POLICY", "MIN_MARGIN_RATE"},
                {"PRODUCT_LISTING_OPTION", "MARKET_PRICE"}, {"PRODUCT_LISTING_OPTION", "MARKET_PRICE_AT"}}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                            + "WHERE TABLE_NAME = ? AND COLUMN_NAME = ?", String.class, column[0], column[1]))
                    .as("%s.%s nullable", column[0], column[1])
                    .isEqualTo("YES");
        }

        // 백필의 불변식: 마켓 식별자가 있는 행은 market_price 를 갖고, 없는 행은 갖지 않는다.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_listing_option WHERE "
                        + "(platform_option_id IS NOT NULL AND (market_price IS NULL OR market_price <> selling_price)) "
                        + "OR (platform_option_id IS NULL AND market_price IS NOT NULL)", Integer.class)).isZero();

        // update 까지 포함한 changeset 이 기록으로 남았는가(적용 중 SQL 오류가 없었다는 증거).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '089-margin-threshold-market-price'",
                Integer.class)).isEqualTo(1);
    }

    /**
     * changeset 094: 상자비의 유효일 컬럼 제거 (FEATURE_2609_56 / PLAN D8).
     *
     * <p>🔴 택배비(carrier_rate)의 effective_date 는 실제 계산에 쓰이므로 그대로 남아 있어야 한다.
     */
    @Test
    void packageEffectiveDateDropped() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PACKAGE' AND COLUMN_NAME = 'EFFECTIVE_DATE'",
                Integer.class)).isZero();

        // 택배비 쪽은 살아 있다.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'CARRIER_RATE' AND COLUMN_NAME = 'EFFECTIVE_DATE'",
                Integer.class)).isEqualTo(1);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '094-package-drop-effective-date'",
                Integer.class)).isEqualTo(1);
    }

    /**
     * changeset 095: 등록일·수정일을 5개 테이블에 붙인다 (FEATURE_2609_59 / PLAN D1 · D3).
     *
     * <p>🔴 두 컬럼은 <b>nullable</b> 이어야 한다. 기존 행이 언제 만들어졌는지는 소급해서 알 수 없어
     * 백필하지 않는다 — NOT NULL 로 만들면 그 순간 거짓 등록일을 지어내게 된다.</p>
     */
    @Test
    void baseEntityAuditColumnsApplied() {
        // 다섯 테이블 모두 두 컬럼이 실존한다(성공하는 count 가 곧 증거). 빈 DB 라 행은 없다.
        for (String table : new String[]{"package", "carrier", "carrier_rate", "commission_rate", "box_recipe"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + table + " WHERE created_date IS NOT NULL OR modified_date IS NOT NULL",
                    Integer.class))
                    .as("created_date/modified_date present on %s", table)
                    .isZero();
        }

        // NULL = 「언제 만들어졌는지 모른다」 → nullable 이 아니면 의미가 성립하지 않는다(D3).
        for (String table : new String[]{"PACKAGE", "CARRIER", "CARRIER_RATE", "COMMISSION_RATE", "BOX_RECIPE"}) {
            for (String column : new String[]{"CREATED_DATE", "MODIFIED_DATE"}) {
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                                + "WHERE TABLE_NAME = ? AND COLUMN_NAME = ?", String.class, table, column))
                        .as("%s.%s nullable", table, column)
                        .isEqualTo("YES");
            }
        }

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '095-baseentity-adoption'",
                Integer.class)).isEqualTo(1);
    }

    /**
     * changeset 096: 회수 송장 출처 + 회수종류 (FEATURE_2609_70 / D12).
     *
     * <p>🔴 두 컬럼 모두 <b>nullable</b> 이다. {@code collect_invoice_source} 의 NULL 은
     * 「출처 불명인 기존 행」이고, {@code return_delivery_type} 의 NULL 은 「아직 안 읽은 행」이라
     * 액션 판정에서 <b>열리는</b> 쪽으로 해석된다(D2) — 백필하지 않는다.
     * <p>⚠️ boolean 컬럼이 없으므로 MySQL BIT 후속(006 패턴)도 필요 없다.
     */
    @Test
    void claimCollectInvoiceSourceApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_claim "
                        + "WHERE collect_invoice_source IS NOT NULL OR return_delivery_type IS NOT NULL",
                Integer.class)).isZero();

        for (String column : new String[]{"COLLECT_INVOICE_SOURCE", "RETURN_DELIVERY_TYPE"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                            + "WHERE TABLE_NAME = 'ORDER_CLAIM' AND COLUMN_NAME = ?", String.class, column))
                    .as("order_claim.%s nullable", column)
                    .isEqualTo("YES");
        }

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '096-1-order-claim-collect-invoice-source'",
                Integer.class)).isEqualTo(1);
    }

    /**
     * changeset 098: 물품 바코드 유일성.
     *
     * <p>🔴 유일 범위는 {@code (tenant_id, barcode_id)} 다 — 같은 EAN 이 여러 테넌트의 카탈로그에
     * 동시에 존재하는 것이 정상이라 단일 컬럼 유일로 걸면 먼저 등록한 테넌트가 코드를 독점한다.
     * <p>⚠️ {@code barcode_id} 는 계속 nullable 이고, 유일 키는 NULL 을 여러 개 허용한다 — 바코드 없는
     * 물품이 1천 건 이상이다. preCondition({@code onFail: HALT}) 은 중복이 남은 DB 에서 배포를 멈춘다.
     */
    @Test
    void productBarcodeUniqueApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PRODUCTS' AND COLUMN_NAME = 'BARCODE_ID'", String.class))
                .isEqualTo("YES");

        // ⚠️ 이 컨텍스트는 클래스 전체가 공유한다 — 넣은 행은 반드시 되돌린다(finally).
        try {
            jdbcTemplate.update("INSERT INTO tenant (id, name) VALUES (2, '두 번째 업체')");
            jdbcTemplate.update("INSERT INTO products (tenant_id, product_name, barcode_id, active) "
                    + "VALUES (1, '아몬드 초코볼', '2087686005954', TRUE)");
            // 바코드 없는 행은 몇 개든 들어간다 (NULL 은 유일 키가 세지 않는다)
            jdbcTemplate.update("INSERT INTO products (tenant_id, product_name, active) VALUES (1, '무바코드1', TRUE)");
            jdbcTemplate.update("INSERT INTO products (tenant_id, product_name, active) VALUES (1, '무바코드2', TRUE)");
            // 🔴 다른 업체는 같은 EAN 을 쓸 수 있어야 한다 — 이게 복합 유일로 간 이유다
            jdbcTemplate.update("INSERT INTO products (tenant_id, product_name, barcode_id, active) "
                    + "VALUES (2, '아몬드 초코볼', '2087686005954', TRUE)");

            assertThatThrownBy(() -> jdbcTemplate.update(
                    "INSERT INTO products (tenant_id, product_name, barcode_id, active) "
                            + "VALUES (1, '어쏘티드 초코볼', '2087686005954', TRUE)"))
                    .isInstanceOf(DataAccessException.class);
        } finally {
            jdbcTemplate.update("DELETE FROM products");
            jdbcTemplate.update("DELETE FROM tenant WHERE id = 2");
        }

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '098-product-barcode-unique'",
                Integer.class)).isEqualTo(1);
    }

    /**
     * changeset 099: 이미 삭제된 물품이 들고 있던 바코드 놓아주기.
     *
     * <p>🔴 빈 DB 에 적용되므로 바뀐 행은 0건이다 — 여기서 검증할 수 있는 것은 (a) 백업 표가 실제로
     * 생겼는가(= rollback 이 되돌릴 근거가 있는가)와 (b) 업데이트 대상을 고르는 조건이 이 DB 방언에서
     * 의도대로 동작하는가 둘이다. (b) 는 H2(MODE=MySQL)의 {@code active = FALSE} 비교와 빈 문자열
     * 제외가 조용히 어긋나면 **활성 물품의 바코드까지 지워지는** 자리라 직접 건다.
     */
    @Test
    void releaseDeletedProductBarcodeApplied() {
        // (a) 롤백 근거 = 백업 표. 조회가 성공하는 것 자체가 표와 컬럼의 존재 증명이다.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_barcode_release_backup "
                        + "WHERE product_id IS NOT NULL OR tenant_id IS NOT NULL OR barcode_id IS NOT NULL",
                Integer.class)).isZero();

        // (b) 선택 조건 — 삭제 + 바코드 있는 행 하나만 고른다.
        // ⚠️ 조건식은 changeset 의 WHERE 절과 같은 문자열이다. 한쪽을 고치면 다른 쪽도 고칠 것.
        try {
            jdbcTemplate.update("INSERT INTO products (tenant_id, product_name, barcode_id, active) "
                    + "VALUES (1, '살아있는 물품', '8801234567890', TRUE)");
            jdbcTemplate.update("INSERT INTO products (tenant_id, product_name, barcode_id, active) "
                    + "VALUES (1, '삭제된 물품', '8809876543210', FALSE)");
            jdbcTemplate.update("INSERT INTO products (tenant_id, product_name, barcode_id, active) "
                    + "VALUES (1, '삭제된 무바코드', '', FALSE)");

            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM products "
                            + "WHERE active = FALSE AND barcode_id IS NOT NULL AND barcode_id <> ''",
                    Integer.class)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT product_name FROM products "
                            + "WHERE active = FALSE AND barcode_id IS NOT NULL AND barcode_id <> ''",
                    String.class)).isEqualTo("삭제된 물품");
        } finally {
            jdbcTemplate.update("DELETE FROM products");
        }

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '099-release-deleted-product-barcode'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void reservedShipmentTablesApplied() {
        // changeset 101 (FEATURE_2609_75): 새 칸 1 + 새 테이블 3.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_shipment WHERE internal_stage IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reserved_shipment", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reserved_shipment_item", Integer.class)).isZero();
        // D28 · D30 — 결과 행마다 실행 시각 칸.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reserved_shipment_item WHERE last_run_at IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tenant_order_setting", Integer.class)).isZero();
    }

    /**
     * changeset 102: purchase places + piece count (FEATURE_2609_76).
     *
     * <p>🔴 Empty database → 102-2 links nothing, but it still seeds the three defaults for every existing tenant
     * (here tenant 1 from 002). Moving real store values is covered by {@link PurchasePlaceMigrationTest}.</p>
     */
    @Test
    void purchasePlaceApplied() {
        assertThat(jdbcTemplate.queryForList(
                "SELECT name FROM purchase_place WHERE tenant_id = 1 ORDER BY sort_order", String.class))
                .containsExactly("이마트", "코스트코", "노브랜드");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM product_purchase_place", Integer.class)).isZero();
        for (String column : new String[]{"COUNT_QUANTITY", "COUNT_UNIT", "STORE"}) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS "
                            + "WHERE TABLE_NAME = 'PRODUCTS' AND COLUMN_NAME = ?", String.class, column))
                    .as("products.%s nullable", column)
                    .isEqualTo("YES");
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '102-%'", Integer.class)).isEqualTo(3);
    }

    /**
     * changeset 103 (FEATURE_2610_06 / D17): platform_category.commission_rate is DECIMAL(5,4), so a fractional
     * percent (10.6% = 0.106) is stored without rounding to a whole percent.
     */
    @Test
    void platformCategoryCommissionRateScaleIsFour() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT NUMERIC_PRECISION FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PLATFORM_CATEGORY' AND COLUMN_NAME = 'COMMISSION_RATE'",
                Integer.class)).isEqualTo(5);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT NUMERIC_SCALE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'PLATFORM_CATEGORY' AND COLUMN_NAME = 'COMMISSION_RATE'",
                Integer.class)).isEqualTo(4);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '103-platform-category-commission-scale'",
                Integer.class)).isEqualTo(1);
    }

    /** changeset 105 (FEATURE_2610_13 / D2 · D83): 11st credential table + the five 11st courier codes. */
    @Test
    void elevenstAccountApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM elevenst_account_credential", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForList(
                "SELECT code FROM carrier_catalog WHERE platform = 'ELEVENST' ORDER BY display_order", String.class))
                .containsExactly("00034", "00012", "00011", "00007", "00002");
    }

    /** changeset 107 (FEATURE_2610_16 / D6 · D14): 11st notice defaults table, created empty. */
    @Test
    void elevenstChannelDefaultApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM elevenst_channel_default WHERE as_notice IS NULL AND return_exchange_notice IS NULL",
                Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID = '107-elevenst-channel-default'",
                Integer.class)).isEqualTo(1);
    }

    /** changeset 110 (FEATURE_2610_18 / D28 · D52 · D93): seller_card · purchase_receipt · purchase_record.receipt_id. */
    @Test
    void receiptIntakeApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM seller_card WHERE hidden_at IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM purchase_receipt WHERE card_id IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM purchase_record WHERE receipt_id IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '110-%'", Integer.class)).isEqualTo(3);
    }

    /**
     * changeset 111 (FEATURE_2610_20 / D3 · D16 · D46): elevenst_settlement_line, created empty, + the three first-month
     * columns on marketplace_account_fixed_cost. 111-3 is MySQL only, so H2 records 111-1 and 111-2.
     */
    @Test
    void elevenstSettlementApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM elevenst_settlement_line WHERE stl_pln_dy IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM marketplace_account_fixed_cost WHERE first_month IS NOT NULL "
                        + "OR first_month_state IS NOT NULL OR first_month_charged IS NOT NULL",
                Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '111-%'", Integer.class)).isEqualTo(2);
    }

    /** changeset 112 (FEATURE_2610_21 / D38): thumbnail_collage, created empty. 112-2 is MySQL only. */
    @Test
    void thumbnailCollageApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM thumbnail_collage WHERE scope_key IS NULL OR layout IS NOT NULL",
                Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '112-%'", Integer.class)).isEqualTo(1);
    }

    /** changeset 117 (FEATURE_2610_29 / D6 · D11): member_dashboard, created empty. */
    @Test
    void memberDashboardApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM member_dashboard WHERE member_id IS NULL OR cards IS NULL",
                Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '117-%'", Integer.class)).isEqualTo(1);
    }

    /** changeset 118 (FEATURE_2610_32) then 119 (FEATURE_2610_33 / D17): thumbnail_photo created, then dropped. */
    @Test
    void thumbnailPhotoDropped() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'THUMBNAIL_PHOTO'",
                Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '118-%'", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '119-%'", Integer.class)).isEqualTo(1);
    }

    /** changeset 124 (FEATURE_2611_03 / D15): shipment_parcel_status_log, empty on an empty database. */
    @Test
    void shipmentParcelStatusLogApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM shipment_parcel_status_log WHERE shipment_parcel_id IS NULL "
                        + "OR from_status IS NULL OR to_status IS NULL OR changed_by IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '124-%'", Integer.class)).isEqualTo(2);
    }

    /** changeset 145 (FEATURE_2612_19 / D18): lotteon_inquiry_attachment, created empty. */
    @Test
    void lotteonInquiryAttachmentApplied() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM lotteon_inquiry_attachment WHERE file_id IS NULL OR open_api_url IS NULL "
                        + "OR status IS NULL", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID LIKE '145-%'", Integer.class)).isEqualTo(1);
    }
}
