package com.automattic.simplenote;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.Intent;

import com.automattic.simplenote.models.Note;
import com.automattic.simplenote.repositories.NoteQueryResult;
import com.automattic.simplenote.repositories.NotesRepository;
import com.simperium.client.Bucket;

import org.junit.Test;
import org.mockito.MockedStatic;

public class NoteListWidgetFactoryCursorTest {
    @Test
    @SuppressWarnings("unchecked")
    public void failedRefreshKeepsLastGoodCursorUntilLaterSuccess() {
        Context context = mock(Context.class);
        Intent intent = mock(Intent.class);
        NotesRepository repository = mock(NotesRepository.class);
        Bucket.ObjectCursor<Note> initialCursor = mock(Bucket.ObjectCursor.class);
        Bucket.ObjectCursor<Note> replacementCursor = mock(Bucket.ObjectCursor.class);

        when(initialCursor.getCount()).thenReturn(2);
        when(replacementCursor.getCount()).thenReturn(4);

        try (MockedStatic<WidgetStreams> streams = mockStatic(WidgetStreams.class)) {
            streams.when(() -> WidgetStreams.notesRepository(context)).thenReturn(repository);
            streams.when(() -> WidgetStreams.searchBlocking(any(), any()))
                .thenReturn(new NoteQueryResult.Notes(initialCursor, null))
                .thenReturn(NoteQueryResult.InvalidQuery.INSTANCE)
                .thenReturn(new NoteQueryResult.Notes(replacementCursor, null));

            NoteListWidgetFactory factory = new NoteListWidgetFactory(context, intent);

            factory.onDataSetChanged();
            assertEquals(2, factory.getCount());

            factory.onDataSetChanged();
            assertEquals(2, factory.getCount());
            verify(initialCursor, never()).close();

            factory.onDataSetChanged();
            assertEquals(4, factory.getCount());
            verify(initialCursor).close();
            verify(replacementCursor, never()).close();

            factory.onDestroy();
            assertEquals(0, factory.getCount());
            verify(replacementCursor).close();
        }
    }
}
