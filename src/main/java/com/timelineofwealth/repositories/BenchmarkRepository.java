package com.timelineofwealth.repositories;

import com.timelineofwealth.entities.Benchmark;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BenchmarkRepository extends JpaRepository<Benchmark, Long> {
    public List<Benchmark> findAllByOrderByBenchmarkid();
}
