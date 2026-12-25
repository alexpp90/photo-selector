package com.photoselectortoolbox.viewmodel

import com.photoselector.core.model.ExifData
import com.photoselectortoolbox.data.model.ImageItem

/**
 * This photo with the EXIF [exif] just read for it. The file's own rating fills the photo in only
 * where nothing says otherwise: a rating the photographer set, a cleared one (0) included, is
 * theirs and the file's older value does not bring it back ([ImageItem.ratingDecided]).
 */
internal fun ImageItem.withExif(exif: ExifData): ImageItem =
    copy(exifData = exif, rating = if (ratingDecided || rating != 0) rating else exif.rating)
