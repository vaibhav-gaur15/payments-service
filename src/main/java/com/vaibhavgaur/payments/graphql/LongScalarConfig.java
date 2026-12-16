package com.vaibhavgaur.payments.graphql;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.IntValue;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.GraphQLScalarType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.graphql.execution.RuntimeWiringConfigurer;

import java.util.Locale;

@Configuration
class LongScalarConfig {

	static final GraphQLScalarType LONG = GraphQLScalarType.newScalar()
		.name("Long")
		.coercing(new Coercing<Long, Long>() {
			@Override
			public Long serialize(Object value, GraphQLContext ctx, Locale locale) {
				return ((Number) value).longValue();
			}

			@Override
			public Long parseValue(Object input, GraphQLContext ctx, Locale locale) {
				try {
					return input instanceof Number n ? n.longValue() : Long.parseLong(input.toString());
				}
				catch (NumberFormatException ex) {
					throw new CoercingParseValueException("not a 64-bit integer: " + input);
				}
			}

			@Override
			public Long parseLiteral(Value<?> input, CoercedVariables vars, GraphQLContext ctx, Locale locale) {
				if (input instanceof IntValue i) {
					return i.getValue().longValueExact();
				}
				if (input instanceof StringValue s) {
					return Long.parseLong(s.getValue());
				}
				throw new CoercingParseLiteralException("not a 64-bit integer");
			}
		})
		.build();

	@Bean
	RuntimeWiringConfigurer longScalar() {
		return wiring -> wiring.scalar(LONG);
	}

}
