package com.nimbusphagia.library.catalog.internal.entity;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.BatchSize;

@Entity
@Table(name = "book")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Book extends CatalogEntity {
  @Column(nullable = false)
  private String title;

  @Column(columnDefinition = "text")
  private String description;

  // The first writer, kept as a column so series and labels can reference it
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "author_id")
  private Author author;

  @Builder.Default
  @ElementCollection
  @CollectionTable(name = "book_contributor", joinColumns = @JoinColumn(name = "book_id"))
  @OrderColumn(name = "position")
  @BatchSize(size = 50) // loads a listing page's contributors in one query
  private List<BookContributor> contributors = new ArrayList<>();

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "publisher_id")
  private Publisher publisher;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "collection_id")
  private Collection collection;

  private Integer collectionVolume;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "series_id")
  private Series series;

  private Integer seriesVolume;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "category_id")
  private Category category;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "subcategory_id")
  private Subcategory subcategory;

  private String country; // From Locale.getIsoCountries();

  private Integer publicationYear;

  private Integer pageCount;

  private String isbn;

  private String deweyNumber; // Full notation, e.g. 863.64

  @Builder.Default
  @ManyToMany(fetch = FetchType.LAZY)
  @BatchSize(size = 50)
  @JoinTable(
      name = "book_tag",
      joinColumns = @JoinColumn(name = "book_id"),
      inverseJoinColumns = @JoinColumn(name = "tag_id"))
  private Set<Tag> tags = new HashSet<>();

  @Builder.Default
  @Column(nullable = false)
  private boolean active = true;
}
