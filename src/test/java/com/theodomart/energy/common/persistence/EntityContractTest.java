package com.theodomart.energy.common.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

/**
 * What every entity promises, future ones included: it is its id, whatever else has changed since it was loaded, and it
 * never writes a secret to a log.
 */
class EntityContractTest {

	private static final List<String> SECRET_NAMES = List.of("hash", "password", "payload");

	static Stream<Class<?>> entities() {
		var scanner = new ClassPathScanningCandidateComponentProvider(false);
		scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
		return scanner.findCandidateComponents("com.theodomart.energy").stream().map(EntityContractTest::load);
	}

	@Test
	void theScanFindsTheEntities() {
		assertThat(entities()).hasSizeGreaterThan(15);
	}

	@ParameterizedTest
	@MethodSource("entities")
	void twoCopiesOfOneRowAreEqualAndTwoRowsAreNot(Class<?> type) throws Exception {
		Object id = newId(type);
		Object loaded = withId(type, id);
		Object loadedAgain = withId(type, id);
		Object another = withId(type, newId(type));

		assertThat(loaded).isEqualTo(loaded).isEqualTo(loadedAgain).hasSameHashCodeAs(loadedAgain);
		assertThat(loaded).isNotEqualTo(another).isNotEqualTo(null).isNotEqualTo(id);
		assertThat(new HashSet<>(List.of(loaded, another))).contains(loadedAgain).hasSize(2);
	}

	@ParameterizedTest
	@MethodSource("entities")
	void toStringNeverShowsASecret(Class<?> type) throws Exception {
		Object entity = withId(type, newId(type));
		Set<String> secrets = new HashSet<>();
		for (Field field : type.getDeclaredFields()) {
			String name = field.getName().toLowerCase(Locale.ROOT);
			if (field.getType() == String.class && SECRET_NAMES.stream().anyMatch(name::contains)) {
				String secret = "secret-" + field.getName();
				field.setAccessible(true);
				field.set(entity, secret);
				secrets.add(secret);
			}
		}

		if (!secrets.isEmpty()) {
			assertThat(entity.toString()).doesNotContain(secrets);
		}
	}

	private static Class<?> load(org.springframework.beans.factory.config.BeanDefinition found) {
		try {
			return Class.forName(found.getBeanClassName());
		}
		catch (ClassNotFoundException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static Object withId(Class<?> type, Object id) throws Exception {
		Constructor<?> forJpa = type.getDeclaredConstructor();
		forJpa.setAccessible(true);
		Object entity = forJpa.newInstance();
		Field field = idField(type);
		field.setAccessible(true);
		field.set(entity, id);
		return entity;
	}

	private static Object newId(Class<?> type) {
		assertThat(idField(type).getType()).as("id of " + type.getSimpleName()).isEqualTo(UUID.class);
		return UUID.randomUUID();
	}

	private static Field idField(Class<?> type) {
		return Arrays.stream(type.getDeclaredFields())
			.filter(field -> field.isAnnotationPresent(Id.class))
			.findFirst()
			.orElseThrow();
	}

}
