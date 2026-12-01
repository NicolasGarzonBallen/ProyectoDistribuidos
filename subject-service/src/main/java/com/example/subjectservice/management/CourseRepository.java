package com.example.subjectservice.management;

import com.example.subjectservice.model.Course;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public interface CourseRepository extends JpaRepository<Course, Long>, JpaSpecificationExecutor<Course> {
    List<Course> findBySubjectId(Long subjectId);
    List<Course> findByDocentId(Long docentId);
    List<Course> findByPeriod(String period);

    /**
     * A2 - Cupo atomico: comprobar y descontar en UNA sola sentencia. La base de datos
     * bloquea la fila durante el UPDATE, asi que dos peticiones simultaneas nunca leen
     * el mismo valor ("leo, comparo, escribo" es justo lo que NO se hace).
     * Devuelve 1 si tomo el cupo; 0 si no habia cupo, el curso esta INACTIVO o no existe.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "UPDATE courses SET enrolled_count = enrolled_count + 1 " +
                   "WHERE id = :id AND enrolled_count < capacity AND (status IS NULL OR status = 'ACTIVO')",
           nativeQuery = true)
    int tryTakeSeat(@Param("id") Long id);

    /** Libera un cupo sin dejarlo nunca negativo. Devuelve 1 si libero, 0 si ya estaba en 0. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "UPDATE courses SET enrolled_count = enrolled_count - 1 WHERE id = :id AND enrolled_count > 0",
           nativeQuery = true)
    int releaseSeat(@Param("id") Long id);
}
