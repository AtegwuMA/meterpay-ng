package com.theodomart.energy.common.openapi;

import com.theodomart.energy.common.error.ErrorCode;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The errors particular to an endpoint, for the API docs. Only those: what follows from the method itself (a token, a
 * role, validation, an id in the path) is added by {@link ErrorResponses}.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ApiErrors {

	ErrorCode[] value();

}
