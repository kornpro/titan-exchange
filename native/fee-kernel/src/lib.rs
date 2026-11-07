//! 개발용 비교 모듈. 금액은 최소 단위 정수, 요율은 1/10,000 단위입니다.
use std::panic::{catch_unwind, AssertUnwindSafe};

const MAX_BATCH: i32 = 4096;
const PANIC: i32 = -6;

fn guarded(action: impl FnOnce() -> i32) -> i32 {
    // unwind panic만 처리합니다. 잘못된 포인터·메모리 고갈·abort는 복구하지 못합니다.
    catch_unwind(AssertUnwindSafe(action)).unwrap_or(PANIC)
}

#[unsafe(no_mangle)]
pub extern "C" fn titan_fee_abi_version() -> i32 {
    1
}

// 계산 없는 언어 경계 호출의 비용을 따로 관측합니다.
#[unsafe(no_mangle)]
pub extern "C" fn titan_echo(value: i64) -> i64 {
    value
}

/// # Safety
/// count개 i64를 읽고 쓸 수 있는 서로 겹치지 않는 두 버퍼가 필요합니다.
/// 호출이 끝날 때까지 살아 있어야 하며 다른 스레드가 동시에 변경하면 안 됩니다.
/// null/정렬/겹침은 검사하지만 포인터의 실제 할당 크기는 확인할 수 없습니다.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn titan_fees(
    amounts: *const i64,
    count: i32,
    rate: i64,
    output: *mut i64,
) -> i32 {
    guarded(|| {
        if !(0..=MAX_BATCH).contains(&count) {
            return -1;
        }
        if !(0..=10_000).contains(&rate) {
            return -2;
        }
        if count == 0 {
            return 0;
        }
        if amounts.is_null() || output.is_null()
            || !(amounts as usize).is_multiple_of(8)
            || !(output as usize).is_multiple_of(8)
        {
            return -3;
        }
        let bytes = count as usize * 8;
        let Some(input_end) = (amounts as usize).checked_add(bytes) else { return -3 };
        let Some(output_end) = (output as usize).checked_add(bytes) else { return -3 };
        if (amounts as usize) < output_end && (output as usize) < input_end {
            return -5;
        }
        // SAFETY: 위에 기재한 호출자 계약. Java 어댑터가 두 Arena 버퍼를 소유합니다.
        let input = unsafe { std::slice::from_raw_parts(amounts, count as usize) };
        let result = unsafe { std::slice::from_raw_parts_mut(output, count as usize) };
        // 먼저 전체 입력을 확인합니다. 업무 오류가 있으면 출력은 전혀 바꾸지 않습니다.
        if input.iter().any(|amount| *amount < 0) {
            return -4;
        }
        for (amount, fee) in input.iter().zip(result.iter_mut()) {
            // 128비트 중간값으로 64비트 금액 곱셈 넘침을 방지합니다.
            *fee = ((*amount as i128 * rate as i128) / 10_000) as i64;
        }
        0
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rounding_and_large_amounts() {
        let input = [0, 9999, 10000, i64::MAX];
        let mut output = [0; 4];
        assert_eq!(unsafe { titan_fees(input.as_ptr(), 4, 1, output.as_mut_ptr()) }, 0);
        assert_eq!(output, [0, 0, 1, i64::MAX / 10000]);
        assert_eq!(unsafe { titan_fees(input.as_ptr(), 4, 10000, output.as_mut_ptr()) }, 0);
        assert_eq!(output, input);
    }

    #[test]
    fn errors_preserve_output() {
        let input = [10000, -1];
        let mut output = [77, 88];
        assert_eq!(unsafe { titan_fees(input.as_ptr(), 2, 1, output.as_mut_ptr()) }, -4);
        assert_eq!(output, [77, 88]);
        assert_eq!(unsafe { titan_fees(input.as_ptr(), 2, 10001, output.as_mut_ptr()) }, -2);
        assert_eq!(unsafe { titan_fees(input.as_ptr(), 4097, 1, output.as_mut_ptr()) }, -1);
        assert_eq!(unsafe { titan_fees(input.as_ptr(), -1, 1, output.as_mut_ptr()) }, -1);
        assert_eq!(output, [77, 88]);
    }

    #[test]
    fn pointer_contract_checks() {
        let mut values = [1_i64, 2];
        assert_eq!(unsafe { titan_fees(std::ptr::null(), 1, 1, values.as_mut_ptr()) }, -3);
        assert_eq!(unsafe { titan_fees(values.as_ptr(), 1, 1, std::ptr::null_mut()) }, -3);
        assert_eq!(unsafe { titan_fees(values.as_ptr(), 2, 1, values.as_mut_ptr()) }, -5);
        let misaligned = unsafe { values.as_ptr().cast::<u8>().add(1).cast::<i64>() };
        let mut output = [0];
        assert_eq!(unsafe { titan_fees(misaligned, 1, 1, output.as_mut_ptr()) }, -3);
        assert_eq!(unsafe { titan_fees(std::ptr::null(), 0, 0, std::ptr::null_mut()) }, 0);
    }

    #[test]
    fn panic_stays_inside_boundary() {
        assert_eq!(guarded(|| panic!("test unwind boundary")), PANIC);
        assert_eq!(titan_fee_abi_version(), 1);
    }
}
