from decimal import Decimal

class PortfolioRiskManager:
    """Fail-closed portfolio budget with correlation/same-side guard."""
    def __init__(self, max_open_risk_pct, max_margin_pct, max_same_side_positions=2,
                 correlation_penalty=Decimal("0.6")):
        self.max_open_risk_pct = max_open_risk_pct
        self.max_margin_pct = max_margin_pct
        self.max_same_side_positions = int(max_same_side_positions)
        self.correlation_penalty = Decimal(str(correlation_penalty))

    def risk_multiplier(self, side, same_side_count=0, adx=None):
        """Scale position risk by signal quality and existing correlated exposure."""
        mult = Decimal("1.0")
        if adx is not None:
            adx_val = float(adx)
            if adx_val >= 28:
                mult *= Decimal("1.15")
            elif adx_val < 18:
                mult *= Decimal("0.75")
        if same_side_count > 0:
            mult *= self.correlation_penalty ** same_side_count
        return max(Decimal("0.25"), min(Decimal("1.25"), mult))

    def authorize(self, equity, current_risk, proposed_risk, current_margin, proposed_margin,
                  same_side_count=0):
        values = [Decimal(str(x)) for x in
                  (equity, current_risk, proposed_risk, current_margin, proposed_margin)]
        equity, current_risk, proposed_risk, current_margin, proposed_margin = values
        if equity <= 0 or min(current_risk, proposed_risk, current_margin, proposed_margin) < 0:
            return False, "invalid_portfolio_values"
        if self.max_open_risk_pct is None:
            return False, "MAX_OPEN_RISK_PCT_not_configured"
        if self.max_margin_pct is None:
            return False, "MAX_PORTFOLIO_MARGIN_PCT_not_configured"
        if same_side_count >= self.max_same_side_positions:
            return False, "correlated_same_side_limit"
        if current_risk + proposed_risk > equity * self.max_open_risk_pct:
            return False, "portfolio_open_risk_limit"
        if current_margin + proposed_margin > equity * self.max_margin_pct:
            return False, "portfolio_margin_limit"
        return True, "OK"
