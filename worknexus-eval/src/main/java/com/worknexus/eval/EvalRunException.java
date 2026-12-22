package com.worknexus.eval;

/**
 * 评测回归阻断异常：本次保真度低于基线容忍范围时抛出。
 */
public class EvalRunException extends RuntimeException {

    public EvalRunException(String message) {
        super(message);
    }
}
