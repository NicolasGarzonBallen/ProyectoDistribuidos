package com.example.subjectservice.management;

import com.example.subjectservice.model.SubjectFile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface SubjectFileRepository extends JpaRepository<SubjectFile, Long> {
    List<SubjectFile> findBySubjectIdOrderByUploadedAtDesc(Long subjectId);
    Optional<SubjectFile> findByIdAndSubjectId(Long id, Long subjectId);
}
