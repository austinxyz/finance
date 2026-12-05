"""Tests for the classification rules engine.

These guard the failure mode that matters: a transfer or a top-up silently
becoming an expense, which inflates a category without any visible error.

Run: python -m unittest discover -s tools/expense-import
"""

from __future__ import annotations

import tempfile
import unittest
from datetime import date
from decimal import Decimal
from pathlib import Path

from importer.classify import RuleError, classify, load_rules
from importer.models import Action, Txn
from importer.report import aggregate

CATEGORIES = {67, 68, 81}


def txn(desc: str, amount: str, raw_type: str = "", day: int = 15) -> Txn:
    return Txn(
        source="chase_checking",
        account="ChaseXXXX",
        txn_date=date(2026, 8, day),
        description=desc,
        amount=Decimal(amount),
        raw_type=raw_type,
    )


def rules_from(toml_text: str):
    with tempfile.NamedTemporaryFile("w", suffix=".toml", delete=False, encoding="utf-8") as fh:
        fh.write(toml_text)
        path = Path(fh.name)
    try:
        return load_rules(path, valid_categories=CATEGORIES)
    finally:
        path.unlink(missing_ok=True)


class TestExclusions(unittest.TestCase):
    """Transfers and top-ups must never land in a category."""

    def setUp(self) -> None:
        self.rules = rules_from("""
[[rule]]
name = "card-payment"
type_is = "LOAN_PMT"
action = "TRANSFER"

[[rule]]
name = "paypal-funding"
desc = '(?i)PAYPAL\\s+INST XFER'
action = "FUNDING"
funding_target = "paypal"

[[rule]]
name = "utility"
desc = '(?i)^PGANDE'
action = "EXPENSE"
category = 68
""")

    def test_card_payment_is_transfer_not_expense(self) -> None:
        [result] = classify([txn("Payment to Chase card ending in NNNN", "-4028.11", "LOAN_PMT")], self.rules)
        self.assertIs(result.action, Action.TRANSFER)
        self.assertIsNone(result.minor_category_id)
        self.assertEqual(result.counted_amount, Decimal("0"))

    def test_paypal_topup_is_funding_not_expense(self) -> None:
        [result] = classify([txn("PAYPAL INST XFER CROCOXU", "-43.00", "ACH_DEBIT")], self.rules)
        self.assertIs(result.action, Action.FUNDING)
        self.assertEqual(result.counted_amount, Decimal("0"))

    def test_real_expense_is_counted_as_positive(self) -> None:
        [result] = classify([txn("PGANDE WEB ONLINE", "-259.24", "ACH_DEBIT")], self.rules)
        self.assertIs(result.action, Action.EXPENSE)
        self.assertEqual(result.minor_category_id, 68)
        self.assertEqual(result.counted_amount, Decimal("259.24"))

    def test_unmatched_stays_unknown(self) -> None:
        [result] = classify([txn("SOME NEW MERCHANT", "-12.34")], self.rules)
        self.assertIs(result.action, Action.UNKNOWN)
        self.assertIsNone(result.minor_category_id)

    def test_excluded_rows_never_reach_the_totals(self) -> None:
        rows = classify(
            [
                txn("Payment to Chase card ending in NNNN", "-4028.11", "LOAN_PMT"),
                txn("PAYPAL INST XFER CROCOXU", "-43.00"),
                txn("PGANDE WEB ONLINE", "-259.24"),
                txn("SOME NEW MERCHANT", "-12.34"),
            ],
            self.rules,
        )
        self.assertEqual(aggregate(rows), {"2026-08": {68: Decimal("259.24")}})


class TestOrderingAndRefunds(unittest.TestCase):
    def test_first_matching_rule_wins(self) -> None:
        rules = rules_from("""
[[rule]]
name = "uber-eats-food"
desc = '(?i)uber ?eats'
action = "EXPENSE"
category = 67

[[rule]]
name = "uber-ride"
desc = '(?i)uber'
action = "EXPENSE"
category = 81
""")
        [result] = classify([txn("UBER EATS SF", "-30.00")], rules)
        self.assertEqual(result.rule, "uber-eats-food")
        self.assertEqual(result.minor_category_id, 67)

    def test_refund_nets_out_within_category(self) -> None:
        rules = rules_from("""
[[rule]]
name = "grocery"
desc = '(?i)safeway'
action = "EXPENSE"
category = 67
""")
        rows = classify(
            [txn("SAFEWAY #123", "-100.00", day=3), txn("SAFEWAY #123 REFUND", "25.00", day=9)],
            rules,
        )
        self.assertEqual(aggregate(rows), {"2026-08": {67: Decimal("75.00")}})


class TestRuleValidation(unittest.TestCase):
    """Malformed rules must fail loudly at load time, never silently."""

    def test_expense_without_category_is_rejected(self) -> None:
        with self.assertRaises(RuleError):
            rules_from('[[rule]]\nname = "x"\ndesc = "a"\naction = "EXPENSE"\n')

    def test_unknown_category_id_is_rejected(self) -> None:
        with self.assertRaises(RuleError):
            rules_from('[[rule]]\nname = "x"\ndesc = "a"\naction = "EXPENSE"\ncategory = 9999\n')

    def test_category_on_non_expense_is_rejected(self) -> None:
        with self.assertRaises(RuleError):
            rules_from('[[rule]]\nname = "x"\ndesc = "a"\naction = "TRANSFER"\ncategory = 67\n')

    def test_bad_regex_is_rejected(self) -> None:
        with self.assertRaises(RuleError):
            rules_from('[[rule]]\nname = "x"\ndesc = "(unclosed"\naction = "TRANSFER"\n')

    def test_funding_rule_without_target_is_rejected(self) -> None:
        """Gate 2 pairs a top-up against its platform's statement.

        Without a target the gate cannot tell which source is missing, so the
        omission must fail at load time rather than silently disarm the gate.
        """
        with self.assertRaises(RuleError) as ctx:
            rules_from('[[rule]]\nname = "paypal-topup"\ndesc = "PAYPAL"\naction = "FUNDING"\n')
        message = str(ctx.exception)
        self.assertIn("paypal-topup", message)
        self.assertIn("funding_target", message)

    def test_funding_target_on_non_funding_rule_is_rejected(self) -> None:
        with self.assertRaises(RuleError):
            rules_from(
                '[[rule]]\nname = "x"\ndesc = "a"\naction = "TRANSFER"\nfunding_target = "paypal"\n'
            )

    def test_funding_target_is_carried_onto_the_verdict(self) -> None:
        rules = rules_from(
            '[[rule]]\nname = "paypal-topup"\ndesc = "(?i)PAYPAL"\n'
            'action = "FUNDING"\nfunding_target = "paypal"\n'
        )
        [result] = classify([txn("PAYPAL INST XFER CROCOXU", "-43.00")], rules)
        self.assertIs(result.action, Action.FUNDING)
        self.assertEqual(result.funding_target, "paypal")


class TestDirectionMatcher(unittest.TestCase):
    """Sign is a first-class property of a transaction, not a detail of its text.

    ``amount_min``/``amount_max`` compare on magnitude, so they cannot separate
    an outflow from an inflow. Inferring direction from wording ("payment from")
    holds only until an institution phrases it differently.
    """

    INBOUND = (
        '[[rule]]\n'
        'name = "reimbursement"\n'
        'desc = "(?i)tennis"\n'
        'direction = "in"\n'
        'action = "IGNORE"\n'
    )
    OUTBOUND = (
        '[[rule]]\n'
        'name = "court-fee"\n'
        'desc = "(?i)tennis"\n'
        'direction = "out"\n'
        'action = "EXPENSE"\n'
        'category = 67\n'
    )

    def test_inbound_rule_ignores_outflows(self) -> None:
        [result] = classify([txn("TENNIS COURT FEE", "-12.00")], rules_from(self.INBOUND))
        self.assertIs(result.action, Action.UNKNOWN)

    def test_inbound_rule_matches_inflows(self) -> None:
        [result] = classify([txn("Tennis", "45.00")], rules_from(self.INBOUND))
        self.assertIs(result.action, Action.IGNORE)

    def test_outbound_rule_ignores_inflows(self) -> None:
        [result] = classify([txn("Tennis", "45.00")], rules_from(self.OUTBOUND))
        self.assertIs(result.action, Action.UNKNOWN)

    def test_outbound_rule_matches_outflows(self) -> None:
        [result] = classify([txn("TENNIS COURT FEE", "-12.00")], rules_from(self.OUTBOUND))
        self.assertIs(result.action, Action.EXPENSE)

    def test_rule_without_direction_matches_both(self) -> None:
        rules = rules_from('[[rule]]\nname = "any"\ndesc = "(?i)tennis"\naction = "IGNORE"\n')
        both = classify([txn("Tennis", "45.00"), txn("TENNIS FEE", "-12.00")], rules)
        self.assertTrue(all(r.action is Action.IGNORE for r in both))

    def test_invalid_direction_is_rejected_at_load_time(self) -> None:
        with self.assertRaises(RuleError) as ctx:
            rules_from(
                '[[rule]]\nname = "x"\ndesc = "a"\ndirection = "sideways"\naction = "IGNORE"\n'
            )
        self.assertIn("direction", str(ctx.exception))


class TestShippedRules(unittest.TestCase):
    """The real rules.toml must load cleanly against the real category list."""

    def test_rules_file_is_valid(self) -> None:
        from importer.report import Categories

        here = Path(__file__).parent
        cats = Categories.load(here / "categories.toml")
        rules = load_rules(here / "rules.toml", valid_categories=cats.ids)
        self.assertGreater(len(rules), 10)

    def test_structural_rules_precede_merchant_rules(self) -> None:
        """A card payment must be caught before any merchant pattern can claim it."""
        from importer.report import Categories

        here = Path(__file__).parent
        cats = Categories.load(here / "categories.toml")
        rules = load_rules(here / "rules.toml", valid_categories=cats.ids)
        [result] = classify([txn("Payment to Chase card ending in NNNN", "-3180.90", "LOAN_PMT")], rules)
        self.assertIs(result.action, Action.TRANSFER)


class TestAugustMerchants(unittest.TestCase):
    """2026-08 跑出来的未匹配笔。"""

    def setUp(self) -> None:
        from importer.report import Categories

        here = Path(__file__).parent
        cats = Categories.load(here / "categories.toml")
        self.rules = load_rules(here / "rules.toml", valid_categories=cats.ids)

    def one_paypal(self, desc: str, amount: str):
        row = Txn(
            source="paypal",
            account="paypal",
            txn_date=date(2026, 8, 25),
            description=desc,
            amount=Decimal(amount),
            raw_type="Mobile Payment",
        )
        [result] = classify([row], self.rules)
        return result

    def test_jifeng_li_payment_is_a_utility_bill(self) -> None:
        result = self.one_paypal("Jifeng Li Mobile Payment", "-243.15")
        self.assertEqual(result.action, "EXPENSE")
        self.assertEqual(result.minor_category_id, 68)

    def test_inbound_payment_from_the_same_person_is_not_a_utility_bill(self) -> None:
        """收到的钱不是开支。"Mobile Payment" 两个方向都出现，
        不限方向的话退款/收款会变成一笔负开支，把当月水电煤冲低 ——
        类目不会看起来坏掉，只是偏小，和 Shihe Cao 那次一模一样。"""
        result = self.one_paypal("Jifeng Li Mobile Payment", "243.15")
        self.assertNotEqual(result.minor_category_id, 68)

    def test_other_peoples_mobile_payments_stay_unmatched(self) -> None:
        """规则认的是这一个人，不是 "Mobile Payment" 这个后缀。
        放宽成后缀匹配，所有人对人付款都会被归成水电煤。"""
        result = self.one_paypal("Someone Else Mobile Payment", "-50.00")
        self.assertNotEqual(result.minor_category_id, 68)


class TestNovemberMerchants(unittest.TestCase):
    """2026-11 跑出来的未匹配笔。"""

    def setUp(self) -> None:
        from importer.report import Categories

        here = Path(__file__).parent
        cats = Categories.load(here / "categories.toml")
        self.rules = load_rules(here / "rules.toml", valid_categories=cats.ids)

    def one(self, desc: str, amount: str, source: str = "chase_card",
            raw_type: str = "Sale"):
        row = Txn(
            source=source,
            account=source,
            txn_date=date(2026, 11, 20),
            description=desc,
            amount=Decimal(amount),
            raw_type=raw_type,
        )
        [result] = classify([row], self.rules)
        return result

    # ---- 餐馆 ----

    def test_november_restaurants_are_dining(self) -> None:
        for desc, amount in [
            ("POPEYES 8971", "-16.49"),
            ("NUTRITION RESTAURANT", "-75.18"),
            ("UEP*SWEETHOME KITCHEN", "-90.63"),
            ("WAGYU GRILL AYCE SUSHI BB", "-114.09"),
        ]:
            with self.subTest(desc):
                self.assertEqual(self.one(desc, amount).minor_category_id, 67)

    # ---- 房产税 ----

    def test_county_property_tax(self) -> None:
        # DTAC = Department of Tax and Collections。一年两期的大额，
        # 落进「水电煤物业」会把那条日常曲线顶出天际
        r = self.one("Santa Clara DTAC DES:SantaClara ID:3930007483 INDN:YANZHAO XU",
                     "-12080.16", source="boa_checking")
        self.assertEqual(r.action, "EXPENSE")
        self.assertEqual(r.minor_category_id, 85)

    # ---- 券商转入 ----

    def test_brokerage_credit_is_a_transfer(self) -> None:
        # 从券商转回支票不是收入。算收入会让当月凭空多出一万块进项
        r = self.one("ROBINHOOD DES:CREDITS ID:130830557 INDN:YANZHAO XU",
                     "10000.00", source="boa_checking")
        self.assertEqual(r.action, "TRANSFER")

    # ---- 校友会报销 ----

    def test_alumni_reimbursement_is_a_transfer(self) -> None:
        # 代付出去的那笔不在本月账单里，所以这 300 既不是收入
        # 也不能冲抵某个开支类目 —— 它只是把垫付的钱还回来
        r = self.one(
            'Zelle payment from ZHEDA ALUMNI NETWORK INC for ""Reimbursement '
            'for pickle ball team"s registrati""; Conf# l05p140qo',
            "300.00", source="boa_checking")
        self.assertEqual(r.action, "TRANSFER")

    # ---- 服装化妆品 ----

    def test_cosmetics_and_athletic_wear(self) -> None:
        self.assertEqual(self.one("US_CLARINS.COM", "-133.65").minor_category_id, 66)
        self.assertEqual(
            self.one("ASICS Corporation 949-4538888 CA", "-159.39",
                     source="robinhood_card").minor_category_id, 66)

    # ---- 其余零散 ----

    def test_pickleball_court_fee_is_recreation(self) -> None:
        self.assertEqual(self.one("SP ENGAGEPICKLEBALL", "-114.40").minor_category_id, 72)

    def test_ap_score_report_is_tuition(self) -> None:
        self.assertEqual(self.one("AP SCORE REPORT", "-15.00").minor_category_id, 82)

    def test_tiny_ebay_refund_is_ignored(self) -> None:
        r = self.one("EBAY INC. DES:INS REFUND ID:401280093 INDN:XU, YANZHAO",
                     "1.38", source="boa_checking")
        self.assertEqual(r.action, "IGNORE")

    # ---- PayPal 充值去重 ----

    def test_rokid_paypal_charge_is_the_expense(self) -> None:
        r = self.one("杭州灵伴科技有限公司 Express Checkout Payment", "-359.00",
                     source="paypal")
        self.assertEqual(r.action, "EXPENSE")
        self.assertEqual(r.minor_category_id, 94)

    def test_rokid_checking_debit_is_only_funding(self) -> None:
        # 支票账户这条是 PayPal 的扣款，不是第二次购买。
        # 两边都当开支，当月就凭空多出 $359，且两条都真实存在、都对得上商户
        r = self.one("HANG ZHOU LING B PURCHASE 1054666739326 WEB ID: 770510487C",
                     "-359.00", source="chase_checking")
        self.assertEqual(r.action, "FUNDING")
        self.assertIsNone(r.minor_category_id)


if __name__ == "__main__":
    unittest.main()


class TestSeptemberMerchants(unittest.TestCase):
    """Rules added after September's BOA statement finally parsed.

    Descriptions here carry only merchant names, organisation names and memo
    text — never the third-party personal names the real Zelle rows contain.
    That is also how the rules themselves are written: matching on "pickup fee"
    rather than on who was paid keeps a recipient's name out of a tracked file
    and generalises to the next person paid for the same thing.
    """

    def setUp(self) -> None:
        from importer.report import Categories

        here = Path(__file__).parent
        cats = Categories.load(here / "categories.toml")
        self.rules = load_rules(here / "rules.toml", valid_categories=cats.ids)

    def one(self, desc: str, amount: str):
        [result] = classify([txn(desc, amount)], self.rules)
        return result

    def test_pickup_fee_is_transport_not_dining(self) -> None:
        """The regression that motivated this class.

        ``zelle-meal-share`` lists ``austin`` among its meal keywords, so a
        Zelle memo reading "pickup fee Austin" was filed as a shared meal. A
        name is not a meal keyword: the memo says what the money bought, and
        this must be matched before that rule gets a chance.
        """
        result = self.one('Zelle payment to SAMPLE PAYEE for "pickup fee Austin"; Conf# ab1', "-92.00")
        self.assertIs(result.action, Action.EXPENSE)
        self.assertEqual(result.minor_category_id, 69)

    def test_alumni_registration_nets_to_zero_on_both_sides(self) -> None:
        """Money collected and passed straight on is not spending.

        Registration fees arrive from one person and leave to the association
        in the same amount. Booking either side as an expense would invent
        spending that never happened; booking only one would leave the month
        off by that amount.
        """
        out = self.one("Zelle payment to NATIONAL CHEKIANG UNIV ALUMNI ASSOC NA for dues", "-90.00")
        inbound = self.one('Zelle payment from SAMPLE PAYER for "registration fee"; Conf# ab2', "120.00")
        self.assertIs(out.action, Action.TRANSFER)
        self.assertIs(inbound.action, Action.TRANSFER)

    def test_registration_inflow_beats_the_small_inbound_meal_default(self) -> None:
        """``zelle-small-inbound-assumed-meal`` claims any inbound Zelle under
        100 as a meal refund. A registration fee must be matched on its memo
        first, whatever the amount."""
        result = self.one('Zelle payment from SAMPLE PAYER for "registration fee"', "80.00")
        self.assertIs(result.action, Action.TRANSFER)

    def test_zju_activity_is_social(self) -> None:
        result = self.one('Zelle payment to SAMPLE PAYEE for "zju meal fee"; Conf# ab3', "-60.00")
        self.assertEqual(result.minor_category_id, 71)

    def test_insurance_premium_debit(self) -> None:
        result = self.one("EBAY INC. DES:INS PREM ID:NNNN INDN:SAMPLE CO ID:NNNN PPD", "-2317.71")
        self.assertEqual(result.minor_category_id, 97)

    def test_company_payment_inflow_is_income(self) -> None:
        result = self.one("COMPANY PAYMENT DES:PAYMENTS ID:NNNN INDN:SAMPLE CO ID:NNNN", "320.00")
        self.assertIs(result.action, Action.INCOME)

    def test_restaurants(self) -> None:
        for desc in (
            "GOCHI JAPANESE FUSION TAP",
            "PHO MAMA",
            "DH NOODLES AND GRILL (",
            "CHINA MAMA (SHANGHAI P",
            "THEMELT",
            "COCOLINI II",
        ):
            with self.subTest(desc=desc):
                self.assertEqual(self.one(desc, "-100.00").minor_category_id, 67)

    def test_solarium_is_grooming_not_dining(self) -> None:
        """Reads like a restaurant, is not one — exactly the kind of merchant
        the ambiguous section exists for."""
        self.assertEqual(self.one("SOLARIUM", "-23.16").minor_category_id, 93)

    def test_entertainment(self) -> None:
        self.assertEqual(self.one("TM *TICKETMASTER", "-596.00").minor_category_id, 72)
        self.assertEqual(self.one("NV PARKS VALLEY FIRE 1", "-15.00").minor_category_id, 72)

    def test_card_annual_fee(self) -> None:
        self.assertEqual(self.one("ANNUAL MEMBERSHIP FEE", "-95.00").minor_category_id, 80)

    def test_hosting_is_business(self) -> None:
        self.assertEqual(self.one("RENDER.COM", "-5.17").minor_category_id, 95)

    def test_gas_and_parking(self) -> None:
        self.assertEqual(self.one("68205 3926 SPEEDWAY", "-60.23").minor_category_id, 69)
        self.assertEqual(self.one("ParkWhiz  Inc.", "-8.50").minor_category_id, 69)

    def test_kaiser_copay_short_code(self) -> None:
        """The existing medical rule matches ``kaiser``; the card descriptor
        says ``KP NCAL``."""
        self.assertEqual(self.one("KP NCAL 0209063 SJO", "-10.00").minor_category_id, 97)

    def test_untagged_recurring_payee_is_transport(self) -> None:
        """Some rows carry no memo at all, only a recipient.

        Matching a person is a deliberate exception to how the rest of
        rules.toml works — every other rule keys off a memo or an organisation,
        which keeps third-party names out of a tracked file and generalises to
        the next payee doing the same thing. Neither applies here: this row has
        nothing but the name. Recorded as a conscious trade rather than an
        oversight, and matched on the given name alone, which is enough to be
        precise.
        """
        result = self.one("Zelle payment to MINGWANG Conf# ab4", "-110.00")
        self.assertIs(result.action, Action.EXPENSE)
        self.assertEqual(result.minor_category_id, 69)


class TestOctoberMerchants(unittest.TestCase):
    """Rules added for 2026-10.

    Descriptions carry merchant names and bank descriptors only. The two
    five-figure rows are matched on their descriptors rather than amounts:
    keying a $26,700 wire on its value would silently reclassify the next wire
    that happens to be for something else.
    """

    def setUp(self) -> None:
        from importer.report import Categories

        here = Path(__file__).parent
        cats = Categories.load(here / "categories.toml")
        self.rules = load_rules(here / "rules.toml", valid_categories=cats.ids)

    def one(self, desc: str, amount: str, raw_type: str = ""):
        [result] = classify([txn(desc, amount, raw_type)], self.rules)
        return result

    def one_venmo(self, desc: str, amount: str):
        """Venmo rows, because several rules are scoped with source_is."""
        row = Txn(
            source="venmo",
            account="venmo",
            txn_date=date(2026, 10, 5),
            description=desc,
            amount=Decimal(amount),
            raw_type="Payment",
        )
        [result] = classify([row], self.rules)
        return result

    def test_wire_in_is_a_transfer_not_income(self) -> None:
        """An inbound wire moves money between the user's own accounts. Booking
        it as income would inflate the year by its full value, and the bank
        descriptor carries no purpose to tell from."""
        result = self.one("WIRE TYPE:WIRE IN DATE: 261019 TIME:0844 ET TRN:NNNN SEQ:NNNN", "26700.00")
        self.assertIs(result.action, Action.TRANSFER)

    def test_paper_check_is_a_transfer(self) -> None:
        result = self.one("Check 146", "-10000.00")
        self.assertIs(result.action, Action.TRANSFER)

    def test_check_rule_does_not_swallow_merchants_named_check(self) -> None:
        """`Check` must anchor to the bank's own "Check <number>" descriptor.
        A loose match would capture merchants with the word in their name."""
        result = self.one("CHECKERS DRIVE IN", "-18.40")
        self.assertIsNot(result.action, Action.TRANSFER)

    def test_brokerage_transfer_covers_interactive_brokers(self) -> None:
        """investment-transfer already listed six brokers; IBKR was missing, so
        a $5,000 funding showed up as unclassified rather than as a transfer."""
        result = self.one(
            "INTERACTIVE BROK DES:ACH TRANSF ID:REQ :NNNN INDN:SAMPLE CO ID:NNNN WEB", "-5000.00"
        )
        self.assertIs(result.action, Action.TRANSFER)

    def test_alumni_refund_mirrors_the_outbound_dues(self) -> None:
        """Dues paid to the association are a TRANSFER, so a refund of them has
        to be one too. Booking the refund as anything else would leave the
        month richer by the refund with no matching expense."""
        result = self.one(
            'Zelle payment from NATIONAL CHEKIANG UNIV ALUMNI ASSOC NA for "Refund from NCUAA 2026"',
            "120.00",
        )
        self.assertIs(result.action, Action.TRANSFER)

    def test_fee_waiver_of_zero_is_ignored(self) -> None:
        result = self.one("BofA Rewards-Wire Fee Waiver of $15", "0.00")
        self.assertIs(result.action, Action.IGNORE)

    def test_october_restaurants(self) -> None:
        for desc in (
            "PEARL BAY RESTAURANT",
            "UEP*ZHANG FEI HOTPOT",
            "SQ *CLOUDLAND RICE NOODLE",
            "BUN BUN CHINESE FOOD",
            "JADE XIANG YUE",
            "SHANGHAI NO. ONE",
            "HUNGRYPANDA US INC.",
            "JINGEGE YAOYAO",
            "GENERAL POT",
            "85C BAKERY CAFE USA",
            "SNACK* CHICHA SAN CHEN",
        ):
            with self.subTest(desc=desc):
                self.assertEqual(self.one(desc, "-100.00").minor_category_id, 67)

    def test_gas_station_with_number_prefix(self) -> None:
        """The gas rule matched `76 ?station`, which misses a 76 franchisee
        trading under its own name."""
        self.assertEqual(self.one("76 - SATNAM PETROLEUM", "-63.87").minor_category_id, 69)

    def test_kaiser_pharmacy_code(self) -> None:
        """Another Kaiser descriptor: KP RX rather than KP NCAL."""
        self.assertEqual(self.one("KP RX CPP 256", "-20.00").minor_category_id, 97)

    def test_permit_and_school_store(self) -> None:
        self.assertEqual(self.one("THE PERMIT STORE", "-3.00").minor_category_id, 69)
        self.assertEqual(self.one("Gray Step School Store", "-0.95").minor_category_id, 65)

    def test_mobil_does_not_match_mobile_payment(self) -> None:
        """`mobil` in the gas pattern was unanchored, so Venmo's "Mobile
        Payment" descriptor read as a fuel purchase.

        Two inbound Venmo payments landed in 行/日常交通 as negative spend and
        netted the month's transport down from $66.87 to $1.37. The category
        did not look empty or broken -- just small.
        """
        result = self.one_venmo("Shihe Cao Mobile Payment", "24.00")
        self.assertNotEqual(result.minor_category_id, 69)

    def test_real_mobil_station_still_matches(self) -> None:
        self.assertEqual(self.one("MOBIL GAS STATION #123", "-52.10").minor_category_id, 69)
        self.assertEqual(self.one("EXXONMOBIL 4771", "-48.00").minor_category_id, 69)

    def test_tmobile_still_reaches_the_utility_rule(self) -> None:
        """T-Mobile must stay a phone bill. It is matched by an earlier rule,
        so this guards the ordering rather than the gas pattern."""
        self.assertEqual(self.one("T-MOBILE PAYMENT", "-90.00").minor_category_id, 68)

    def test_bare_food_note_on_venmo_is_a_meal(self) -> None:
        """venmo-small-assumed-meal caps at 100, and venmo-meal's keyword list
        had no plain "food", so a $128.50 repayment noted "Food" fell through."""
        result = self.one_venmo("Food", "128.50")
        self.assertIs(result.action, Action.EXPENSE)
        self.assertEqual(result.minor_category_id, 67)

    def test_high_school_charge_is_tuition_not_dining(self) -> None:
        """`evergreen` sits in the restaurant keyword list, so a $280.80 charge
        from Evergreen Valley High School was filed as dining. A school is not
        a restaurant, and the specific rule has to precede the keyword."""
        result = self.one("EVERGREEN VALLEY HIGH SCH", "-280.80")
        self.assertEqual(result.minor_category_id, 82)

    def test_school_store_still_goes_to_childcare(self) -> None:
        """The two school rules must not collide: a store charge stays 65."""
        self.assertEqual(self.one("Gray Step School Store", "-0.95").minor_category_id, 65)

    def test_evergreen_alone_is_a_gas_station(self) -> None:
        """Chase's own merchant category for this row is Gas. The restaurant
        keyword list had `evergreen`, which claimed it first; the keyword is
        gone now, so nothing should pull a bare EVERGREEN into dining."""
        result = self.one("EVERGREEN", "-67.22")
        self.assertEqual(result.minor_category_id, 69)

    def test_dropping_evergreen_leaves_the_other_restaurants_alone(self) -> None:
        """Guard on the edit itself: the keyword was removed from a list of
        eight, and a bad edit there would silently unclassify the rest."""
        for desc in ("FENG HOTPOT", "NOODLE TALK", "CHEUNG HING", "PARIS BAGUETTE"):
            with self.subTest(desc=desc):
                self.assertEqual(self.one(desc, "-50.00").minor_category_id, 67)
