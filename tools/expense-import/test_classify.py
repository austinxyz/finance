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
