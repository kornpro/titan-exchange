import copy
import unittest
from verify_jwks import verify_trace


class VerifyJwksTest(unittest.TestCase):
    def rows(self):
        return [{"uuid": "trace", "root_uuid": "trace", "sequence": i, "message": message}
                for i, message in enumerate(("HTTP_STARTED method=POST dispatch=REQUEST",
                    "JWKS_FETCH_FAILED reason=HTTP_STATUS status=503 duration_ms=1",
                    "HTTP_DISPATCH_FINISHED status=401"), 1)]

    def test_matching_trace_passes(self):
        verify_trace(self.rows(), self.rows())

    def test_error_redispatch_uses_final_response(self):
        rows = self.rows()
        rows[-1]["message"] = "HTTP_DISPATCH_FINISHED status=500"
        rows += [{"uuid": "trace", "root_uuid": "trace", "sequence": 4,
                  "message": "HTTP_STARTED method=GET dispatch=ERROR"},
                 {"uuid": "trace", "root_uuid": "trace", "sequence": 5,
                  "message": "HTTP_DISPATCH_FINISHED status=401"}]
        verify_trace(copy.deepcopy(rows), rows)

    def test_missing_or_changed_log_fails(self):
        for rows in (self.rows()[:-1], self.rows() + [self.rows()[-1]]):
            with self.assertRaises(ValueError):
                verify_trace(self.rows(), rows)

    def test_string_sequence_fails_even_when_signature_matches(self):
        rows = self.rows()
        for row in rows:
            row["sequence"] = str(row["sequence"])
        with self.assertRaises(ValueError):
            verify_trace(self.rows(), rows)

    def test_wrong_order_or_success_response_fails(self):
        for change in ("order", "response"):
            rows = self.rows()
            if change == "order":
                rows[0]["message"], rows[1]["message"] = rows[1]["message"], rows[0]["message"]
            else:
                rows[-1]["message"] = "HTTP_DISPATCH_FINISHED status=200"
            with self.assertRaises(ValueError):
                verify_trace(copy.deepcopy(rows), rows)


if __name__ == "__main__":
    unittest.main()
